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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.proctor.shieldplayer.AppState
import me.proctor.shieldplayer.Prefs
import me.proctor.shieldplayer.Screen
import me.proctor.shieldplayer.sync.Perf
import me.proctor.shieldplayer.sync.SetupServer
import me.proctor.shieldplayer.sync.SyncManager

/** Settings > Profiles and sync, and Performance. Most setup happens on the laptop page; this is the TV side. */
@Composable
fun SyncSection(state: AppState, onSetup: () -> Unit) {
    val t = theme
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val st by state.sync.status.collectAsState()
    var tick by remember { mutableIntStateOf(0) }
    @Suppress("UNUSED_EXPRESSION") tick
    LaunchedEffect(Unit) { while (true) { delay(5_000); state.sync.refreshStatus(); tick++ } }

    SectionTitle("Profiles and sync", Modifier.padding(start = Dims.gutter, top = 28.dp))
    Column(Modifier.padding(start = Dims.gutter, end = Dims.gutter)) {
        TvText("Watching as ${state.profile?.name ?: "-"} · ${state.profiles.size} profile${if (state.profiles.size == 1) "" else "s"} on this TV.", color = t.textMuted, modifier = Modifier.padding(top = 6.dp))
        TvText(st.text + if (st.pending > 0) " ${st.pending} change${if (st.pending == 1) "" else "s"} waiting." else "", color = if (st.ok) t.text else t.textMuted, maxLines = 2, modifier = Modifier.padding(top = 4.dp))
        TvText(SyncManager.NOTE, color = t.textMuted, size = TvType.small, maxLines = 2, modifier = Modifier.padding(top = 4.dp))
        state.sync.pairingCode()?.let { code ->
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 10.dp)) {
                TvText("Pairing code for other TVs:", color = t.textMuted)
                Spacer(Modifier.width(14.dp))
                TitleText(code.chunked(3).joinToString(" "), size = TvType.hero)
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(14.dp), modifier = Modifier.padding(top = 12.dp)) {
            PillButton("Open setup page on a laptop", onClick = onSetup, primary = true)
            PillButton("Switch profile", onClick = { state.screen = Screen.Profiles })
            if (state.sync.mode == SyncManager.Mode.NONE) PillButton("This TV is the hub", onClick = { scope.launch { withContext(Dispatchers.IO) { state.sync.becomeHub() }; state.showToast("This TV is the hub. Pair others with its code.") } })
            else {
                PillButton("Sync now", onClick = { scope.launch { val ok = withContext(Dispatchers.IO) { state.sync.syncNow() }; state.showToast(if (ok) "Synced" else "Hub not reachable") } })
                PillButton("Stop syncing", onClick = { state.sync.leaveHub(); state.showToast("Not syncing. Everything stays on this TV.") })
            }
        }
    }

    SectionTitle("Performance", Modifier.padding(start = Dims.gutter, top = 28.dp))
    Column(Modifier.padding(start = Dims.gutter, end = Dims.gutter)) {
        TvText(Perf.label(ctx) + ". Light uses simpler motion, smaller pictures and at most 2 multiview tiles.", color = t.textMuted, maxLines = 2, modifier = Modifier.padding(top = 6.dp))
        val cur = Prefs.performance(ctx)
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.padding(top = 10.dp)) {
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
    var url by remember { mutableStateOf<String?>(null) }
    val close = remember { FocusRequester() }
    BackHandler { onDone() }
    DisposableEffect(Unit) {
        val main = android.os.Handler(android.os.Looper.getMainLooper())
        val srv = SetupServer(ctx) { main.post { state.refreshProfiles() } }
        url = if (runCatching { srv.start() }.getOrDefault(false)) srv.url else null
        onDispose { srv.stop() }
    }
    LaunchedEffect(Unit) { runCatching { close.requestFocus() }; delay(30 * 60_000L); onDone() }
    Box(Modifier.fillMaxSize().background(Color(0xCC000000)), contentAlignment = Alignment.Center) {
        Panel(Modifier.width(760.dp).trapFocus(), color = t.overlayPanel) {
            Row(Modifier.padding(30.dp), verticalAlignment = Alignment.CenterVertically) {
                url?.let { QrImage(it, Modifier.size(200.dp)) }
                Spacer(Modifier.width(26.dp))
                Column {
                    TitleText("Set up on a laptop", size = TvType.rowTitle)
                    TvText(if (url != null) "Open this address in a browser on the same network:" else "Needs Wi-Fi or Ethernet.", color = t.textMuted, maxLines = 2)
                    url?.let { androidx.tv.material3.Text(it, color = t.accent, fontSize = TvType.small, fontFamily = t.font, maxLines = 3) }
                    Spacer(Modifier.height(6.dp))
                    TvText("Logins, profiles, OpenSubtitles, teams, the hub and backups. Home network only; closes when you close this.", color = t.textMuted, size = TvType.small, maxLines = 3)
                    Spacer(Modifier.height(12.dp))
                    PillButton("Close", onClick = onDone, modifier = Modifier.focusRequester(close))
                }
            }
        }
    }
}
