package me.proctor.shieldplayer.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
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
import me.proctor.shieldplayer.CacheCleaner
import me.proctor.shieldplayer.Doctor
import me.proctor.shieldplayer.DoctorAdvice
import me.proctor.shieldplayer.DoctorStore
import me.proctor.shieldplayer.LivePrefs
import me.proctor.shieldplayer.NetLinkReader
import me.proctor.shieldplayer.SettingsMenu
import me.proctor.shieldplayer.Verdict

/**
 * 1.18 Playback doctor in the live player: one plain line and one button, over the top of the picture (out of the
 * channel panel and the Game Companion). OK fixes, Back closes; it closes on its own after [DOCTOR_CARD_MS].
 */
@Composable
/**
 * [onHold]: Hold OK on the card (1.19.1). The card takes focus for 20 s after a stall, and Hold OK used to land on its
 * button and apply the fix (a lighter feed or a bigger buffer) instead of opening Options; now it closes the card and
 * opens Options, as everywhere else in the player.
 */
fun DoctorCard(advice: DoctorAdvice, onFix: () -> Unit, onDismiss: () -> Unit, modifier: Modifier = Modifier, onHold: (() -> Unit)? = null) {
    val t = theme
    val button = remember { FocusRequester() }
    BackHandler { onDismiss() }
    LaunchedEffect(advice) { runCatching { button.requestFocus() }; delay(DOCTOR_CARD_MS); onDismiss() }
    Panel(modifier.widthIn(max = 640.dp).trapFocus().probe("doctor_card"), color = t.overlayPanel, radius = 16.dp) {
        Column(Modifier.padding(horizontal = 22.dp, vertical = 16.dp)) {
            TvText(advice.line, color = Color.White, maxLines = 2, weight = t.titleWeight)
            Spacer(Modifier.padding(top = 10.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                PillButton(advice.button, onClick = onFix, primary = true, modifier = Modifier.focusRequester(button), onLongClick = onHold)
                Spacer(Modifier.width(16.dp))
                TvText("Back to close", color = t.textMuted, size = TvType.small)
            }
        }
    }
}

const val DOCTOR_CARD_MS = 20_000L

/**
 * Settings > Playback > Playback doctor: run the check on demand. Wi-Fi (or cable), the speed the last live stream
 * arrived at against what it needed, and the buffer, each with a plain verdict. Reset puts every channel back on the
 * normal buffer; "Guide off by an hour?" jumps to the guide time setting.
 */
@Composable
fun PlaybackDoctorSettings(state: AppState) {
    val t = theme
    val ctx = LocalContext.current
    val store = remember { DoctorStore.of(ctx) }
    var run by remember { mutableIntStateOf(0) }
    var verdicts by remember { mutableStateOf<List<Verdict>?>(null) }
    var checking by remember { mutableStateOf(false) }
    LaunchedEffect(run) {
        checking = true
        val link = withContext(Dispatchers.IO) { NetLinkReader.read(ctx) }
        verdicts = listOf(Doctor.wifiVerdict(link), Doctor.speedVerdict(store.last), Doctor.bufferVerdict(store.raisedCount()))
        if (run > 0) delay(400) // long enough to see that it ran
        checking = false
    }
    SectionTitle("Playback doctor", Modifier.padding(start = Dims.gutter, top = 28.dp))
    TvText("Checks why live TV pauses. Cats Eye also does this on its own when a channel keeps pausing.",
        color = t.textMuted, maxLines = 2, modifier = Modifier.padding(start = Dims.gutter, end = Dims.gutter, top = 6.dp))
    val raised = remember(run) { store.raisedCount() }
    val runFocus = remember { FocusRequester() }
    PillRow(Modifier.padding(start = Dims.gutter, top = 12.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        PillButton(if (checking) "Checking…" else "Run the check", onClick = { run++ }, primary = true, modifier = Modifier.focusRequester(runFocus))
        if (raised > 0) PillButton("Reset buffers ($raised)", onClick = {
            // Focus moves first: the button goes away with the reset, and lost focus would fall to the menu's top.
            runCatching { runFocus.requestFocus() }
            store.reset(); run++; state.showToast("Every channel is back on the normal buffer")
        })
        PillButton("Guide off by an hour?", onClick = { SettingsMenu.jumpTo = SettingsMenu.Block.GUIDE })
    }
    Column(Modifier.padding(start = Dims.gutter, end = Dims.gutter, top = 14.dp).probe("doctor_verdicts"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        verdicts?.forEach { v -> VerdictRow(v) }
    }
}

@Composable
private fun VerdictRow(v: Verdict) {
    val t = theme
    val mark = when (v.ok) { true -> "✓"; false -> "!"; null -> "?" }
    val markColor = when (v.ok) { true -> Color(0xFF4CC38A); false -> Color(0xFFF0A040); null -> t.textMuted }
    Row(verticalAlignment = Alignment.Top) {
        TvText(mark, color = markColor, weight = t.titleWeight, modifier = Modifier.width(28.dp))
        Column {
            TvText("${v.label}: ${v.value}", maxLines = 2)
            TvText(v.verdict, color = t.textMuted, size = TvType.meta, maxLines = 2)
        }
    }
}

/**
 * Settings > Live TV and guide > Guide times (1.18, "Guide off by an hour?"). Earlier and Later move every guide time
 * by an hour; As sent puts it back. The Guide's Menu and the doctor page both jump here.
 */
@Composable
fun GuideShiftSettings(state: AppState) {
    val t = theme
    val h = state.guide.shiftHours
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        if (SettingsMenu.takeFocus(SettingsMenu.Block.GUIDE)) {
            // After the menu's own first focus (two frames), so this one wins.
            repeat(2) { androidx.compose.runtime.withFrameNanos { } }
            runCatching { first.requestFocus() }
        }
    }
    TvText("Guide off by an hour?", weight = t.titleWeight, modifier = Modifier.padding(start = Dims.gutter, top = 18.dp))
    TvText(LivePrefs.guideShiftWords(h) + ". If programmes start an hour early or late, move them here.",
        color = t.textMuted, maxLines = 2, modifier = Modifier.padding(start = Dims.gutter, end = Dims.gutter, top = 4.dp).probe("guide_shift_words"))
    PillRow(Modifier.padding(start = Dims.gutter, top = 10.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        PillButton("Earlier by 1 hour", onClick = { state.guide.setShift(h - 1); state.showToast(LivePrefs.guideShiftWords(h - 1)) }, modifier = Modifier.focusRequester(first).probe("guide_shift_earlier"))
        PillButton("Later by 1 hour", onClick = { state.guide.setShift(h + 1); state.showToast(LivePrefs.guideShiftWords(h + 1)) })
        // Focus moves first: "As sent" goes away at 0, and lost focus would fall to the menu's top (garage Shield).
        if (h != 0) PillButton("As sent", onClick = { runCatching { first.requestFocus() }; state.guide.setShift(0); state.showToast(LivePrefs.guideShiftWords(0)) })
    }
}

/** Settings > Advanced > Clear cache (1.18): what the caches use, and one button. Logins and the rest stay. */
@Composable
fun ClearCacheSettings(state: AppState) {
    val t = theme
    val ctx = LocalContext.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var tick by remember { mutableIntStateOf(0) }
    var usage by remember { mutableStateOf<Pair<Long, Long>?>(null) }
    var clearing by remember { mutableStateOf(false) }
    var subs by remember { mutableStateOf<Pair<Int, Long>?>(null) }
    var tier by remember { mutableStateOf(me.proctor.shieldplayer.StorageGuard.tier) }
    LaunchedEffect(tick) {
        usage = withContext(Dispatchers.IO) { runCatching { CacheCleaner.usage(CacheCleaner.dirs(ctx)) }.getOrNull() }
        subs = withContext(Dispatchers.IO) { runCatching { me.proctor.shieldplayer.StorageGuard.subtitleUsage(ctx) }.getOrNull() }
        tier = withContext(Dispatchers.IO) { me.proctor.shieldplayer.StorageGuard.refresh(ctx, force = true) }
    }
    SectionTitle("Storage", Modifier.padding(start = Dims.gutter, top = 28.dp))
    TvText(usage?.let { (c, all) -> "Caches use ${mb(c)} of the ${mb(all)} Cats Eye stores on this TV." } ?: "Adding up storage…",
        color = t.textMuted, modifier = Modifier.padding(start = Dims.gutter, end = Dims.gutter, top = 6.dp).probe("cache_usage"))
    // 1.19: downloaded subtitles are kept by Clear cache, so they're counted on their own line (spec).
    subs?.let { (n, b) -> TvText("Subtitles: $n file${if (n == 1) "" else "s"}, ${mb(b)}", color = t.textMuted,
        modifier = Modifier.padding(start = Dims.gutter, end = Dims.gutter, top = 4.dp).probe("subtitle_usage")) }
    if (tier != me.proctor.shieldplayer.StoragePlan.Tier.NORMAL) TvText(
        if (tier == me.proctor.shieldplayer.StoragePlan.Tier.LOW) "This TV is nearly full, so caches are kept as small as they go."
        else "This TV is short on space, so caches are kept smaller.",
        color = t.textMuted, size = TvType.meta, modifier = Modifier.padding(start = Dims.gutter, end = Dims.gutter, top = 4.dp).probe("storage_tier"))
    TvText("Clearing removes pictures, guide downloads and title details, which come back as you browse. Your logins, profiles, watch history, settings and hub pairing stay.",
        color = t.textMuted, size = TvType.meta, maxLines = 3, modifier = Modifier.padding(start = Dims.gutter, end = Dims.gutter, top = 4.dp))
    PillRow(Modifier.padding(start = Dims.gutter, top = 12.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        PillButton(if (clearing) "Clearing…" else "Clear cache", onClick = {
            if (clearing) return@PillButton
            clearing = true
            scope.launch {
                val freed = withContext(Dispatchers.IO) { runCatching { CacheCleaner.clear(ctx) }.getOrDefault(0L) }
                state.cacheCleared()
                clearing = false; tick++
                state.showToast("Cleared ${mb(freed)}. You're still signed in.")
            }
        })
    }
}

private fun mb(bytes: Long): String = when {
    bytes >= 1_000_000_000L -> "%.1f GB".format(bytes / 1e9)
    bytes >= 10_000_000L -> "${bytes / 1_000_000} MB"
    bytes >= 1_000_000L -> "%.1f MB".format(bytes / 1e6)
    else -> "${(bytes / 1000).coerceAtLeast(if (bytes > 0) 1 else 0)} KB"
}

/**
 * 1.18 (owner: favorite teams were only settable from the phone setup page or the CLI): Settings > Sports and scores
 * > Your Teams on the TV. League pills, then the league's teams as checkable pills (48 dp targets, the Look's colours).
 * The same list and the same record as the setup page ([me.proctor.shieldplayer.sync.Teams], `cfg/teams`), so a
 * change syncs through the hub to every TV, as it always has.
 */
@Composable
fun YourTeamsSettings(state: AppState) {
    val t = theme
    var league by remember { mutableStateOf(YourTeams.LEAGUES.first().first) }
    var picked by remember { mutableStateOf(me.proctor.shieldplayer.sync.Teams.selected(state.sync.store)) }
    SectionTitle("Your Teams", Modifier.padding(start = Dims.gutter, top = 28.dp))
    TvText(YourTeams.summary(picked), color = t.textMuted, maxLines = 2,
        modifier = Modifier.padding(start = Dims.gutter, end = Dims.gutter, top = 6.dp).probe("teams_summary"))
    // Review 1.18-b LOW C: entries that name no team (from an old import) are shown, with a way to drop them.
    var odd by remember { mutableStateOf(me.proctor.shieldplayer.sync.Teams.unreadable(state.sync.store)) }
    if (odd.isNotEmpty()) PillRow(Modifier.padding(start = Dims.gutter, end = Dims.gutter, top = 8.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        TvText("Kept, can't tell which team: " + odd.joinToString(", ") { it.take(30) }, color = t.textMuted, size = TvType.meta, maxLines = 2)
        PillButton("Drop them", onClick = {
            me.proctor.shieldplayer.sync.Teams.dropUnreadable(state.sync.store); odd = emptyList(); state.showToast("Dropped what named no team")
        })
    }
    PillRow(Modifier.padding(start = Dims.gutter, top = 12.dp).probe("teams_leagues"), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        YourTeams.LEAGUES.forEach { (key, label) ->
            val n = picked.count { it.startsWith("$key.") }
            PillButton(label + if (n > 0) " ($n)" else "", selected = key == league, onClick = { league = key })
        }
    }
    PillRow(Modifier.padding(start = Dims.gutter, end = Dims.gutter, top = 12.dp).probe("teams_list"), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        YourTeams.teams(league).forEach { (key, name) ->
            val on = key in picked
            PillButton((if (on) "✓  " else "") + name, selected = on, onClick = {
                // Review 1.18-b MED B: toggle against the record as it is now (another TV, the phone or the CLI may
                // have changed it since this page opened), never the list remembered when the page opened.
                picked = YourTeams.toggle(me.proctor.shieldplayer.sync.Teams.selected(state.sync.store), key)
                me.proctor.shieldplayer.sync.Teams.save(state.sync.store, picked)
                state.teamsChanged() // Home's team rows and Sports Now order follow at once
                state.showToast(if (key in picked) "$name added to Your Teams" else "$name removed from Your Teams")
            })
        }
    }
}

/** The pure parts of Your Teams (tested in YourTeamsTest). */
object YourTeams {
    val LEAGUES = listOf("nfl" to "NFL", "nba" to "NBA", "nhl" to "NHL", "mlb" to "MLB", "ncaa" to "College")

    /** A league's teams as (key, name), names without the league suffix, sorted by name. */
    fun teams(league: String): List<Pair<String, String>> = me.proctor.shieldplayer.sync.Teams.ALL.entries
        .filter { it.key.startsWith("$league.") }
        .map { it.key to it.value.substringBeforeLast(" (") }
        .sortedBy { it.second }

    fun toggle(picked: List<String>, key: String): List<String> = if (key in picked) picked - key else picked + key

    fun summary(picked: List<String>): String {
        val names = picked.mapNotNull { me.proctor.shieldplayer.sync.Teams.ALL[it]?.substringBeforeLast(" (") }
        return if (names.isEmpty()) "No teams picked. Picked teams come first on Home and in Sports Now, for everyone in the house."
        else "Following " + names.joinToString(", ") + ". They come first on Home and in Sports Now, for everyone in the house."
    }
}
