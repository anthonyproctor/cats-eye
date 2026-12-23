package me.proctor.shieldplayer.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import me.proctor.shieldplayer.AppState
import me.proctor.shieldplayer.Catalog
import me.proctor.shieldplayer.Channel
import me.proctor.shieldplayer.ChannelEdits
import me.proctor.shieldplayer.FocusNudge
import me.proctor.shieldplayer.LivePrefs
import me.proctor.shieldplayer.Pip
import me.proctor.shieldplayer.Reminder
import me.proctor.shieldplayer.ReminderStore
import me.proctor.shieldplayer.ReminderAlarm
import me.proctor.shieldplayer.PendingTune
import me.proctor.shieldplayer.Screen
import me.proctor.shieldplayer.StreamInfo
import me.proctor.shieldplayer.titleCase

// ------------------------------------------------------------------ settings

/** Settings > Live TV: open on last channel, reminders, channel edits. (Picture-in-picture is under Advanced, 1.17.) */
@Composable
fun LiveSettingsSection(state: AppState, onEditChannels: () -> Unit) {
    val t = theme
    val ctx = LocalContext.current
    var v by remember { mutableIntStateOf(0) } // re-read prefs after a change
    SectionTitle("Live TV", Modifier.padding(start = Dims.gutter, top = 28.dp))
    androidx.compose.runtime.key(v) {
        val openLast = LivePrefs.openOnLast(ctx)
        val reminders = ReminderStore.load(ctx).pruned(System.currentTimeMillis() / 1000).items.size
        PillRow(Modifier.padding(start = Dims.gutter, top = 12.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            PillButton(if (openLast) "When Cats Eye opens: last channel" else "When Cats Eye opens: Home", onClick = { LivePrefs.setOpenOnLast(ctx, !openLast); v++ })
            PillButton("Edit channels…", onClick = onEditChannels)
            if (reminders > 0) PillButton("Clear $reminders reminder" + (if (reminders == 1) "" else "s"), onClick = {
                ReminderStore.save(ctx, me.proctor.shieldplayer.ReminderList(emptyList())); ReminderUi.changed(); v++; state.showToast("Reminders cleared")
            })
        }
    }
}


/**
 * Settings > Advanced (1.17 cuts: moved out of the player's Channel tools): stream info, the Home key's
 * picture-in-picture, and the last channel watched's buffer, decoder and Test feeds.
 */
@Composable
fun PlayerToolsSettings(state: AppState) {
    val t = theme
    val ctx = LocalContext.current
    var v by remember { mutableIntStateOf(0) }
    TvText("Player tools", weight = t.titleWeight, modifier = Modifier.padding(start = Dims.gutter, top = 18.dp))
    androidx.compose.runtime.key(v) {
        val info = LivePrefs.streamInfo(ctx)
        val pip = LivePrefs.autoPip(ctx)
        PillRow(Modifier.padding(start = Dims.gutter, top = 8.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            PillButton(if (info) "Stream info on live TV: on" else "Stream info on live TV: off", selected = info, onClick = { LivePrefs.setStreamInfo(ctx, !info); v++ })
            if (Pip.supported(ctx)) PillButton(if (pip) "Picture in picture: Home key keeps a small window" else "Picture in picture: off (Home stops live TV)", selected = pip,
                onClick = { LivePrefs.setAutoPip(ctx, !pip); v++ })
        }
        val ch = state.lastLiveChannel()
        if (ch == null) {
            TvText("Watch a channel first: its buffer, decoder and feed test show here.", color = t.textMuted, size = TvType.small, maxLines = 2, modifier = Modifier.padding(start = Dims.gutter, top = 8.dp))
        } else {
            TvText("For ${ch.name} (the last channel watched):", color = t.textMuted, maxLines = 1, modifier = Modifier.padding(start = Dims.gutter, end = Dims.gutter, top = 10.dp))
            val buf = LivePrefs.buffer(ctx, ch.streamId)
            val dec = LivePrefs.decoder(ctx, ch.streamId)
            PillRow(Modifier.padding(start = Dims.gutter, top = 8.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                // 1.18: say so when the doctor gave this channel the bigger buffer (picking one here takes over from it).
                val doctorRaised = buf == me.proctor.shieldplayer.BufferPreset.NORMAL && me.proctor.shieldplayer.DoctorStore.of(ctx).raised(ch.streamId)
                PillButton(if (doctorRaised) "Buffer: Steady (set by the Playback doctor)" else "Buffer: ${buf.label}", onClick = { LivePrefs.setBuffer(ctx, ch.streamId, buf.next()); me.proctor.shieldplayer.DoctorStore.of(ctx).forget(ch.streamId); state.showToast("Buffer for ${ch.name}: ${buf.next().label}"); v++ })
                PillButton("Decoder: ${dec.label}", onClick = { LivePrefs.setDecoder(ctx, ch.streamId, dec.next()); state.showToast("Decoder for ${ch.name}: ${dec.next().label}"); v++ })
                state.feeds.groupOf(ch.streamId)?.let { g ->
                    PillButton("Test feeds (${g.size})", onClick = {
                        state.feeds.pendingTest = ch.streamId
                        state.play(state.categoryName(ch.categoryId)?.titleCase() ?: ch.name, "settings:test", listOf(ch), 0)
                    })
                }
            }
        }
    }
}

// ------------------------------------------------------------------ player overlays

/** Stream details: picture, sound, bitrate, decoder, buffer. Never the address (it carries the login). */
@Composable
fun StreamInfoPanel(lines: List<Pair<String, String>>, modifier: Modifier = Modifier) {
    val t = theme
    Panel(modifier.width(520.dp), color = t.overlayPanel, radius = 16.dp) {
        Column(Modifier.padding(horizontal = 22.dp, vertical = 16.dp)) {
            TvText("Stream info", weight = t.titleWeight, color = Color.White)
            Spacer(Modifier.height(6.dp))
            lines.forEach { (k, v) ->
                Row(Modifier.padding(vertical = 2.dp)) {
                    TvText(k, color = t.textMuted, modifier = Modifier.width(150.dp))
                    TvText(v, color = Color.White, maxLines = 2, modifier = Modifier.weight(1f))
                }
            }
            TvText("Settings > Advanced > Stream info to hide", color = t.textMuted, size = TvType.small, modifier = Modifier.padding(top = 6.dp))
        }
    }
}


// ------------------------------------------------------------------ reminders

object ReminderUi {
    /** A reminder prompts (and switches at its start time) only once signed in and past "Who's watching?", so a
     *  PIN-locked profile is chosen first; until then it waits (M1). */
    fun ready(signedIn: Boolean, screen: Screen): Boolean = signedIn && screen != Screen.Loading && screen != Screen.Login && screen != Screen.Profiles && screen != Screen.FirstRun

    var version by mutableIntStateOf(0)
    /** Bumped by MainActivity on resume so a notification tap is picked up. */
    var tapped by mutableIntStateOf(0)
    fun changed() { version++ }

    fun has(ctx: android.content.Context, streamId: String, start: Long) = ReminderStore.load(ctx).has(streamId, start)

    /** Adds or removes a reminder; returns the toast to show. */
    fun toggle(ctx: android.content.Context, ch: Channel, title: String, start: Long, stop: Long): String {
        val now = System.currentTimeMillis() / 1000
        val l = ReminderStore.load(ctx)
        if (l.has(ch.streamId, start)) { ReminderStore.save(ctx, l.remove(ch.streamId, start)); changed(); return "Reminder removed" }
        val added = l.add(Reminder(ch.streamId, ch.name, title, start, stop), now)
            ?: return if (start <= now) "That's already on" else "You have ${me.proctor.shieldplayer.ReminderList.MAX} reminders (the most). Clear some in Settings."
        ReminderStore.save(ctx, added); changed()
        ReminderAlarm.askPermission(ctx as? android.app.Activity)
        return "Reminder set. Cats Eye switches to ${ch.name} when it starts."
    }

    /** 1.31 Coming Up: is this game reminded (any start time, ESPN may move it)? */
    fun hasGame(ctx: android.content.Context, gameId: String) = ReminderStore.load(ctx).hasGame(gameId)

    /**
     * 1.31 Coming Up: OK sets or clears a game reminder. At the start it asks "Tune in?" and never switches by itself.
     * [channel] is the provider's channel when the guide already lists the game; [where] names it or the network.
     */
    fun toggleGame(ctx: android.content.Context, gameId: String, teamKey: String, title: String, startSec: Long, channel: Channel?, where: String?, timeKnown: Boolean = true): String {
        val now = System.currentTimeMillis() / 1000
        val l = ReminderStore.load(ctx)
        if (l.hasGame(gameId)) { ReminderStore.save(ctx, l.removeGame(gameId)); changed(); return "Reminder removed" }
        // Review S2: no time yet: kept pending (never armed at ESPN's midnight placeholder) until Coming Up sees the time.
        val r = Reminder(gameId, (channel?.name ?: where.orEmpty()).take(80), title, startSec, startSec + 3 * 3600, game = teamKey, tune = channel?.streamId, pending = !timeKnown)
        val added = l.add(r, now) ?: return if (startSec <= now) "That's already on" else "You have ${me.proctor.shieldplayer.ReminderList.MAX} reminders (the most). Clear some in Settings."
        ReminderStore.save(ctx, added); changed()
        ReminderAlarm.askPermission(ctx as? android.app.Activity)
        return if (timeKnown) "Reminder set. Cats Eye asks when $title starts." else "Reminder set for when the time is posted."
    }
}

/** Watches the reminder list and shows the prompt; at the start time it switches channel unless told not to. */
@Composable
fun ReminderHost(state: AppState) {
    val ctx = LocalContext.current
    var due by remember { mutableStateOf<Reminder?>(null) }
    val signedIn = state.creds != null && state.screen != Screen.Loading && state.screen != Screen.Login
    LaunchedEffect(signedIn) { if (signedIn) ReminderAlarm.arm(ctx, ReminderStore.load(ctx)) } // re-arm on app start
    // A notification tap or a due reminder: only once signed in and past the profile picker (a PIN-locked profile asks first).
    val ready = ReminderUi.ready(signedIn, state.screen)
    LaunchedEffect(ready, ReminderUi.tapped) {
        if (!ready) return@LaunchedEffect
        val key = PendingTune.take() ?: return@LaunchedEffect
        ReminderStore.load(ctx).items.firstOrNull { it.key == key }?.let { r ->
            ReminderStore.save(ctx, ReminderStore.load(ctx).remove(r.streamId, r.start))
            if (r.isGame) state.tuneGame(r) // 1.31: the notification's tap is the "Tune in"
            else if (!state.tuneStream(r.streamId)) state.showToast("${r.channelName} isn't in your channels any more")
        }
    }
    LaunchedEffect(ReminderUi.version, signedIn) {
        if (!signedIn) return@LaunchedEffect
        while (true) {
            val now = System.currentTimeMillis() / 1000
            val l = ReminderStore.load(ctx).pruned(now)
            ReminderStore.save(ctx, l) // writes only when something was pruned
            if (due == null) l.due(now)?.let { due = it }
            delay(((l.secondsToNext(now) ?: 30L).coerceIn(1L, 30L)) * 1000)
        }
    }
    val r = due ?: return
    LaunchedEffect(r.key) { state.closePregame() } // a due reminder comes first: two panels can't share focus (review 1.42 #1)
    if (!ready) return // kept as due: the prompt (and its switch) comes after the profile is chosen (M1)
    fun finish(watch: Boolean) {
        ReminderStore.save(ctx, ReminderStore.load(ctx).remove(r.streamId, r.start))
        due = null
        if (watch && r.isGame) state.tuneGame(r)
        else if (watch) {
            val already = (state.screen as? Screen.Player)?.let { p -> p.channels.getOrNull(p.index)?.streamId == r.streamId } == true
            if (!already && !state.tuneStream(r.streamId)) state.showToast("${r.channelName} isn't in your channels any more")
        }
        FocusNudge.bump()
    }
    ReminderPrompt(r, onWatch = { finish(true) }, onDismiss = { finish(false) })
}

/** 1.42: OK on a game that starts soon. Watching its pregame show comes first; the reminder is one press down. */
@Composable
fun PregamePrompt(a: AppState.PregameAsk, onAnswer: (Boolean?) -> Unit) {
    val t = theme
    val first = remember { FocusRequester() }
    var has by remember { mutableStateOf(false) }
    BackHandler { onAnswer(null) }
    LaunchedEffect(a) {
        val until = System.currentTimeMillis() + 1_000
        while (!has && System.currentTimeMillis() < until) { runCatching { first.requestFocus() }; withFrameNanos { } }
    }
    val zone = java.time.ZoneId.systemDefault()
    val now = System.currentTimeMillis()
    val at = me.proctor.shieldplayer.game.SchedTime.label(a.startMs, now, zone, android.text.format.DateFormat.is24HourFormat(LocalContext.current), true)
    Box(Modifier.fillMaxSize().background(Color(0xB3000000)), contentAlignment = Alignment.Center) {
        Panel(Modifier.width(640.dp).trapFocus().probe("pregame"), color = t.backgroundSolid) {
            Column(Modifier.padding(26.dp)) {
                TitleText(a.title, size = TvType.rowTitle)
                TvText((if (a.startMs > now) "Starts " + at.replaceFirst("Today", "today").replaceFirst("Tomorrow", "tomorrow") else "Starting soon") + "  ·  ${a.channel.name}", color = t.textMuted, modifier = Modifier.padding(top = 6.dp))
                Column(Modifier.padding(top = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    PillButton("Go to channel now", onClick = { onAnswer(true) }, primary = true,
                        modifier = Modifier.fillMaxWidth().focusRequester(first).onFocusChanged { has = it.isFocused }.probe("pregame:go").probeFocus("pregame:go"))
                    if (a.reminded || a.startMs > now) PillButton(if (a.reminded) "Remove the reminder" else "Set a reminder", onClick = { onAnswer(false) },
                        modifier = Modifier.fillMaxWidth().probe("pregame:remind").probeFocus("pregame:remind"))
                }
            }
        }
    }
}

@Composable
private fun ReminderPrompt(r: Reminder, onWatch: () -> Unit, onDismiss: () -> Unit) {
    val t = theme
    val first = remember { FocusRequester() }
    var now by remember { mutableLongStateOf(System.currentTimeMillis() / 1000) }
    BackHandler { onDismiss() }
    var has by remember { mutableStateOf(false) }
    // Asked again until it lands: a panel this one replaced (the 1.42 choice) holds focus until it has left the screen.
    LaunchedEffect(Unit) {
        val until = System.currentTimeMillis() + 1_000
        while (!has && System.currentTimeMillis() < until) { runCatching { first.requestFocus() }; withFrameNanos { } }
    }
    LaunchedEffect(r.key) {
        while (true) {
            now = System.currentTimeMillis() / 1000
            // 1.31: a game reminder never switches by itself; it asks, and goes quietly 15 minutes in.
            if (r.isGame) { if (now >= r.start + 15 * 60) { onDismiss(); break } }
            else if (now >= r.start) { onWatch(); break }
            delay(500)
        }
    }
    if (Pip.inPip) return // the switch still happens at the start time; no prompt in a small window
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        // 1.43: solid, like the pregame choice: this one opens over a page of text as often as over video.
        Panel(Modifier.padding(top = 40.dp).width(640.dp).trapFocus().probe("reminder"), color = t.backgroundSolid) {
            Column(Modifier.padding(26.dp)) {
                TvText("Reminder", color = t.accent, weight = t.titleWeight)
                val left = (r.start - now).coerceAtLeast(0)
                if (r.isGame) {
                    // 1.31 Coming Up: "Broncos at Jets is on. Tune in?" It waits for an answer.
                    TitleText(if (left > 0) "${r.title} starts soon" else "${r.title} is on", size = TvType.rowTitle, modifier = Modifier.padding(top = 4.dp))
                    TvText((if (r.channelName.isNotBlank()) "${r.channelName}  ·  " else "") + "Tune in?", color = t.textMuted, modifier = Modifier.padding(top = 6.dp))
                    Row(Modifier.padding(top = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        PillButton("Tune in", onClick = onWatch, primary = true, modifier = Modifier.focusRequester(first).onFocusChanged { has = it.isFocused }.probe("reminder:go").probeFocus("reminder:go"))
                        PillButton("Not now", onClick = onDismiss)
                    }
                    return@Column
                }
                TitleText(r.title, size = TvType.rowTitle, modifier = Modifier.padding(top = 4.dp))
                TvText("On ${r.channelName}  ·  " + (if (left > 0) "switching in ${StreamInfo.clock(left * 1000)}" else "starting now"), color = t.textMuted, modifier = Modifier.padding(top = 6.dp))
                Row(Modifier.padding(top = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    PillButton("Watch now", onClick = onWatch, primary = true, modifier = Modifier.focusRequester(first).onFocusChanged { has = it.isFocused }.probe("reminder:go").probeFocus("reminder:go"))
                    PillButton("Not this time", onClick = onDismiss)
                }
            }
        }
    }
}

// ------------------------------------------------------------------ channel editor

private sealed interface EditDialog {
    data class ChannelActions(val ch: Channel) : EditDialog
    data class Rename(val title: String, val initial: String, val save: (String) -> Unit) : EditDialog
    data class PickGroup(val ch: Channel) : EditDialog
    data class ConfirmDeleteGroup(val id: String, val name: String) : EditDialog
}

/**
 * Edit channels: hide, rename, reorder, and custom groups. Left: groups (yours first, then the provider's).
 * Right: that group's channels, hidden ones dimmed. OK on a channel opens its actions.
 */
@Composable
fun ChannelEditor(state: AppState, focusStreamId: String?, onClose: () -> Unit) {
    val t = theme
    var edits by remember { mutableStateOf(state.channelEdits()) }
    fun save(e: ChannelEdits) { edits = e; state.saveChannelEdits(e) }
    val raw = state.rawLive.filter { state.showAdult || !Catalog.isAdult(it.category.name) }
    val byId = remember(raw) { HashMap<String, Channel>().apply { raw.forEach { g -> g.channels.forEach { putIfAbsent(it.streamId, it) } } } }
    // Groups: id, name, custom?
    val groups = edits.groups.map { Triple(ChannelEdits.CUSTOM_PREFIX + it.id, it.name, true) } + raw.map { Triple(it.category.id, it.category.name.titleCase(), false) }
    var selected by remember {
        mutableStateOf(focusStreamId?.let { id -> raw.firstOrNull { g -> g.channels.any { it.streamId == id } }?.category?.id } ?: groups.firstOrNull()?.first)
    }
    var dialog by remember { mutableStateOf<EditDialog?>(null) }
    var focusChannel by remember { mutableStateOf(focusStreamId) }
    val keyboard = remember { KeyboardHost() }
    val groupList = rememberLazyListState()
    val chanList = rememberLazyListState()
    val chanFocus = remember { FocusRequester() }
    val groupFocus = remember { FocusRequester() }

    fun membersOf(catId: String?): List<Channel> {
        if (catId == null) return emptyList()
        if (ChannelEdits.isCustom(catId)) {
            val g = edits.groups.firstOrNull { ChannelEdits.CUSTOM_PREFIX + it.id == catId } ?: return emptyList()
            return g.streamIds.mapNotNull { byId[it] }
        }
        val g = raw.firstOrNull { it.category.id == catId } ?: return emptyList()
        return ChannelEdits.reorder(g.channels, edits.order[catId]) { it.streamId }
    }
    val members = membersOf(selected)
    fun shownName(c: Channel) = edits.renamed[c.streamId] ?: c.name

    BackHandler(enabled = dialog == null && keyboard.target == null) { onClose() }
    LaunchedEffect(Unit) {
        val i = members.indexOfFirst { it.streamId == focusChannel }
        if (i >= 0) { chanList.scrollToItem(i); runCatching { chanFocus.requestFocus() } } else runCatching { groupFocus.requestFocus() }
    }
    LaunchedEffect(dialog) { if (dialog == null) runCatching { (if (members.any { it.streamId == focusChannel }) chanFocus else groupFocus).requestFocus() } }

    Box(Modifier.fillMaxSize().background(t.backgroundSolid.copy(alpha = 0.97f))) {
        Column(Modifier.fillMaxSize().padding(start = Dims.gutter, end = Dims.gutter, top = Dims.safeTop, bottom = 20.dp)) {
            TitleText("Edit channels")
            TvText("Changes stay on this TV. The provider's list isn't touched; Reset brings it back.", color = t.textMuted, modifier = Modifier.padding(top = 4.dp))
            Row(Modifier.fillMaxSize().padding(top = 14.dp)) {
                Column(Modifier.width(320.dp).fillMaxHeight()) {
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        PillButton("＋ New group", onClick = {
                            dialog = EditDialog.Rename("Name the new group", "", { n ->
                                val id = java.lang.Long.toString(System.currentTimeMillis(), 36)
                                val e = edits.withGroup(n, id)
                                if (e === edits) state.showToast("Couldn't add a group (empty name, or ${ChannelEdits.MAX_GROUPS} already)") else { save(e); selected = ChannelEdits.CUSTOM_PREFIX + id }
                            })
                        })
                        if (!edits.isEmpty) PillButton("Reset all", onClick = { save(ChannelEdits()); state.showToast("Back to the provider's list") })
                    }
                    Spacer(Modifier.height(10.dp))
                    LazyColumn(state = groupList, verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxSize()) {
                        itemsIndexed(groups, key = { _, g -> g.first }) { _, g ->
                            val sel = g.first == selected
                            PillButton((if (g.third) "★ " else "") + g.second, selected = sel, onClick = { selected = g.first; focusChannel = null },
                                modifier = Modifier.fillMaxWidth().let { if (sel) it.focusRequester(groupFocus) else it })
                        }
                    }
                }
                Spacer(Modifier.width(24.dp))
                Column(Modifier.weight(1f).fillMaxHeight()) {
                    val custom = selected?.let { ChannelEdits.isCustom(it) } == true
                    if (custom) {
                        val gid = selected!!.removePrefix(ChannelEdits.CUSTOM_PREFIX)
                        val g = edits.groups.firstOrNull { it.id == gid }
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.padding(bottom = 10.dp)) {
                            PillButton("Rename group", onClick = { g?.let { gg -> dialog = EditDialog.Rename("Rename group", gg.name, { n -> save(edits.renameGroup(gid, n)) }) } })
                            PillButton("Delete group", onClick = { g?.let { dialog = EditDialog.ConfirmDeleteGroup(it.id, it.name) } })
                        }
                        if (members.isEmpty()) TvText("Empty. Add channels from any group: OK on a channel > Add to a group.", color = t.textMuted, maxLines = 2)
                    }
                    LazyColumn(state = chanList, verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxSize()) {
                        itemsIndexed(members, key = { _, c -> c.streamId }) { i, c ->
                            val hidden = c.streamId in edits.hidden
                            val label = listOfNotNull(c.number?.toString(), shownName(c)).joinToString("  ") +
                                (if (hidden) "  ·  hidden" else "") + (if (c.streamId in edits.renamed) "  ·  was ${c.name}" else "")
                            Box(Modifier.fillMaxWidth().let { if (c.streamId == focusChannel) it.focusRequester(chanFocus) else it }) {
                                PillButton(label, onClick = { focusChannel = c.streamId; dialog = EditDialog.ChannelActions(c) },
                                    modifier = Modifier.fillMaxWidth().a11y("${i + 1} of ${members.size}: $label"))
                            }
                        }
                    }
                }
            }
        }

        when (val d = dialog) {
            is EditDialog.ChannelActions -> {
                val c = d.ch
                val hidden = c.streamId in edits.hidden
                val cat = selected ?: ""
                val ids = members.map { it.streamId }
                val pos = ids.indexOf(c.streamId)
                val actions = buildList<Pair<String, () -> Unit>> {
                    add("Rename…" to { dialog = EditDialog.Rename("Rename ${c.name}", shownName(c), { n -> save(edits.withName(c.streamId, n.takeIf { it != c.name })) }) })
                    if (c.streamId in edits.renamed) add("Use the provider's name (${c.name})" to { save(edits.withName(c.streamId, null)); dialog = null })
                    add((if (hidden) "Show this channel" else "Hide this channel") to { save(edits.withHidden(c.streamId, !hidden)); dialog = null })
                    if (pos > 0) add("Move up" to { save(edits.moved(cat, ids, c.streamId, -1)) })
                    if (pos in 0 until ids.lastIndex) add("Move down" to { save(edits.moved(cat, ids, c.streamId, +1)) })
                    add("Add to a group…" to { dialog = EditDialog.PickGroup(c) })
                    if (ChannelEdits.isCustom(cat)) add("Remove from this group" to { save(edits.removeFromGroup(cat.removePrefix(ChannelEdits.CUSTOM_PREFIX), c.streamId)); focusChannel = null; dialog = null })
                    add("Done" to { dialog = null })
                }
                ActionMenu(shownName(c) + if (pos >= 0) "  ·  ${pos + 1} of ${ids.size}" else "", actions) { dialog = null }
            }
            is EditDialog.PickGroup -> {
                val actions = edits.groups.map { g -> g.name to { save(edits.addToGroup(g.id, d.ch.streamId)); state.showToast("Added to ${g.name}"); dialog = null } } +
                    listOf("＋ New group…" to {
                        dialog = EditDialog.Rename("Name the new group", "", { n ->
                            val id = java.lang.Long.toString(System.currentTimeMillis(), 36)
                            val e = edits.withGroup(n, id)
                            if (e !== edits) { save(e.addToGroup(id, d.ch.streamId)); state.showToast("Added to $n") }
                        })
                    })
                ActionMenu("Add ${shownName(d.ch)} to", actions) { dialog = null }
            }
            is EditDialog.ConfirmDeleteGroup -> ActionMenu("Delete ${d.name}? Its channels stay in their own groups.", listOf(
                "Delete" to { save(edits.deleteGroup(d.id)); selected = groups.firstOrNull { !it.third }?.first; dialog = null },
                "Keep it" to { dialog = null },
            )) { dialog = null }
            is EditDialog.Rename -> RenameDialog(d.title, d.initial, keyboard, onSave = { n -> d.save(n); if (dialog === d) dialog = null }) { dialog = null }
            null -> {}
        }
        TvKeyboard(keyboard, Modifier.align(Alignment.BottomCenter))
        Toast(state.toast)
    }
}

@Composable
private fun ActionMenu(title: String, actions: List<Pair<String, () -> Unit>>, onDismiss: () -> Unit) {
    val t = theme
    val first = remember { FocusRequester() }
    BackHandler { onDismiss() }
    LaunchedEffect(title) { runCatching { first.requestFocus() } }
    Box(Modifier.fillMaxSize().background(Color(0xB3000000)), contentAlignment = Alignment.Center) {
        Panel(Modifier.width(560.dp).trapFocus(), color = t.overlayPanel) {
            Column(Modifier.padding(26.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                TvText(title, weight = t.titleWeight, maxLines = 2)
                actions.forEachIndexed { i, (label, act) ->
                    PillButton(label, onClick = act, modifier = Modifier.fillMaxWidth().let { if (i == 0) it.focusRequester(first) else it })
                }
            }
        }
    }
}

@Composable
private fun RenameDialog(title: String, initial: String, keyboard: KeyboardHost, onSave: (String) -> Unit, onDismiss: () -> Unit) {
    val t = theme
    var text by remember { mutableStateOf(initial) }
    val field = remember { TvFieldState() }
    BackHandler(enabled = keyboard.target == null) { onDismiss() }
    LaunchedEffect(Unit) { runCatching { field.shell.requestFocus() } }
    Box(Modifier.fillMaxSize().background(Color(0xB3000000)), contentAlignment = Alignment.TopCenter) {
        Panel(Modifier.padding(top = 60.dp).width(620.dp).trapFocus(), color = t.overlayPanel) {
            Column(Modifier.padding(26.dp)) {
                TvText(title, weight = t.titleWeight)
                Spacer(Modifier.height(10.dp))
                TvTextField(text, { text = it.take(ChannelEdits.MAX_NAME) }, "Name", fieldState = field, keyboard = keyboard, label = "Name",
                    imeAction = ImeAction.Done, onImeAction = { ChannelEdits.cleanName(text)?.let(onSave) })
                Row(Modifier.padding(top = 14.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    PillButton("Save", primary = true, onClick = { ChannelEdits.cleanName(text)?.let(onSave) ?: onDismiss() })
                    PillButton("Cancel", onClick = onDismiss)
                }
            }
        }
    }
}
