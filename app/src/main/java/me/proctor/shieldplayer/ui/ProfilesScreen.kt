package me.proctor.shieldplayer.ui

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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Border
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.Glow
import androidx.tv.material3.Surface
import androidx.tv.material3.Text
import me.proctor.shieldplayer.AppState
import me.proctor.shieldplayer.PinHash
import me.proctor.shieldplayer.sync.Profile
import me.proctor.shieldplayer.sync.Profiles


/** "Who's watching?": one card per person, plus Add profile. A profile PIN is asked before switching. */
@Composable
fun ProfilesScreen(state: AppState) {
    val t = theme
    val first = remember { FocusRequester() }
    var pinFor by remember { mutableStateOf<Profile?>(null) }
    var adding by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<Profile?>(null) }
    var newName by remember { mutableStateOf("") }
    val keyboard = remember { KeyboardHost() }
    val field = remember { TvFieldState() }
    // 1.47: Rename, beside Avatar. A person with a PIN is asked for it first.
    var renaming by remember { mutableStateOf<Profile?>(null) }
    var renamePin by remember { mutableStateOf<Profile?>(null) }
    var renamed by remember { mutableStateOf("") }
    val renameField = remember { TvFieldState().apply { maxLength = Profiles.NAME_MAX } }
    val renameButtons = remember { HashMap<String, FocusRequester>() }
    var focusRename by remember { mutableStateOf<String?>(null) }
    fun startRename(p: Profile) { adding = false; renamed = p.name; renaming = p; renameField.editing = true }
    fun endRename() { focusRename = renaming?.id ?: renamePin?.id; renaming = null; renamePin = null }
    // 1.50: also as the names come back (Back while "Loading Sam's Home…"): they were gone, and the highlight with them.
    LaunchedEffect(state.pickedEarly != null) { runCatching { first.requestFocus() } }
    // Focus goes back to the Rename button once the field or the PIN pad has left the screen.
    LaunchedEffect(focusRename) { focusRename?.let { id -> withFrameNanos { }; runCatching { renameButtons[id]?.requestFocus() }; focusRename = null } }
    // 1.48: Back goes to the screen that opened this (it used to leave the app). Asked by the TV itself: somebody is picked first.
    androidx.activity.compose.BackHandler(enabled = state.canLeaveProfiles) { state.leaveProfiles() }
    androidx.activity.compose.BackHandler(enabled = adding) { adding = false }
    androidx.activity.compose.BackHandler(enabled = renaming != null) { endRename() }

    // 1.49.2: picked before the catalog behind this is ready: the wait says whose Home is on its way, from the press on. Back picks again.
    val early = state.pickedEarly
    androidx.activity.compose.BackHandler(enabled = early != null) { state.unpick() }
    if (early != null) {
        Box(Modifier.fillMaxSize().padding(top = 146.dp), contentAlignment = Alignment.TopCenter) { LoadingLine(PageWords.home(early.name, state.profiles.size), Modifier.probe("pick-loading")) }
        return
    }

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().padding(top = 90.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            TitleText("Who's watching?", size = TvType.hero)
            Spacer(Modifier.height(30.dp))
            // Scrolls sideways when a big household doesn't fit (it used to run off the screen from the fifth person).
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = Dims.gutter, vertical = 14.dp), horizontalArrangement = Arrangement.spacedBy(28.dp)) {
                state.profiles.forEachIndexed { i, p ->
                    key(p.id) { Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        ProfileCard(p.name, Color(state.profileColor(p)), locked = p.pin.isNotEmpty(), current = p.id == state.profile?.id, avatar = p.avatar,
                            modifier = if (p.id == state.profile?.id || (i == 0 && state.profiles.none { it.id == state.profile?.id })) Modifier.focusRequester(first) else Modifier) {
                            if (state.lockedHere(p)) state.google.locked(p) else if (p.pin.isNotEmpty()) pinFor = p else state.chooseProfile(p)
                        }
                        Spacer(Modifier.height(8.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            PillButton("Avatar", onClick = { editing = p })
                            PillButton("Rename", onClick = { if (state.lockedHere(p)) state.google.locked(p) else if (p.pin.isNotEmpty()) renamePin = p else startRename(p) },
                                modifier = Modifier.focusRequester(renameButtons.getOrPut(p.id) { FocusRequester() }).probe("rename:${p.id}"))
                        }
                    } }
                }
                ProfileCard("Add profile", t.tile, plus = true) { renaming = null; adding = true; field.editing = true }
            }
            Spacer(Modifier.height(22.dp))
            // In the line's place, so the field is on the screen with the keyboard closed too.
            renaming?.let { p ->
                Box(Modifier.width(420.dp).probe("renamefield")) {
                    TvTextField(renamed, { renamed = it.take(Profiles.NAME_MAX) }, "Name", fieldState = renameField, keyboard = keyboard, imeAction = ImeAction.Done, label = "New name",
                        onImeAction = { if (state.renameProfile(p.id, renamed)) endRename() else state.showToast("Type a name.") })
                }
            } ?: TvText("Lists, history and where you stopped belong to each person, on every TV.", color = t.textMuted)
            if (adding) {
                Spacer(Modifier.height(24.dp))
                Box(Modifier.width(420.dp)) {
                    TvTextField(newName, { newName = it }, "Name", fieldState = field, keyboard = keyboard, imeAction = ImeAction.Done, label = "Name",
                        onImeAction = { if (newName.isNotBlank()) { val p = state.addProfile(newName); newName = ""; adding = false; state.chooseProfile(p) } })
                }
            }
        }
        editing?.let { p -> AvatarPicker(state, p) { editing = null; runCatching { first.requestFocus() } } }
        pinFor?.let { p ->
            PinPad("Enter ${p.name}'s PIN", onDone = { pin -> (PinHash.hash(pin, p.id) == p.pin).also { if (it) { pinFor = null; state.chooseProfile(p) } } }, onDismiss = { pinFor = null })
        }
        renamePin?.let { p ->
            PinPad("Enter ${p.name}'s PIN", onDone = { pin -> (PinHash.hash(pin, p.id) == p.pin).also { if (it) { renamePin = null; startRename(p) } } }, onDismiss = { endRename() })
        }
        TvKeyboard(keyboard, Modifier.align(Alignment.BottomCenter))
        Toast(state.toast)
    }
}

@Composable
private fun ProfileCard(name: String, color: Color, modifier: Modifier = Modifier, locked: Boolean = false, current: Boolean = false, plus: Boolean = false, avatar: String? = null, onClick: () -> Unit) {
    val t = theme
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Surface(
            onClick = onClick,
            modifier = modifier.a11y(if (plus) "Add profile" else "Profile: $name" + (if (locked) ", PIN" else "") + (if (current) ", watching now" else "")).size(150.dp),
            shape = ClickableSurfaceDefaults.shape(CircleShape),
            colors = ClickableSurfaceDefaults.colors(containerColor = color, focusedContainerColor = color, contentColor = Color.White, focusedContentColor = Color.White),
            scale = ClickableSurfaceDefaults.scale(focusedScale = 1.1f),
            border = ClickableSurfaceDefaults.border(focusedBorder = Border(androidx.compose.foundation.BorderStroke(4.dp, t.focusBorder), shape = CircleShape)),
            glow = ClickableSurfaceDefaults.glow(focusedGlow = Glow(t.glow, 16.dp)),
        ) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                if (plus) Text("+", fontSize = 64.sp, fontFamily = t.font, fontWeight = t.titleWeight)
                else ProfileAvatar(name, avatar, color, 150.dp, ring = 5.dp)
            }
        }
        Spacer(Modifier.height(14.dp))
        TvText(name + if (locked) "  🔒" else "", weight = if (current) t.titleWeight else t.bodyWeight)
    }
}


/** Pick a built-in avatar (Initial first) and the profile color. Only the ids sync. */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
fun AvatarPicker(state: AppState, p: Profile, onDone: () -> Unit) {
    val t = theme
    val first = remember { FocusRequester() }
    androidx.activity.compose.BackHandler { onDone() }
    LaunchedEffect(Unit) { runCatching { first.requestFocus() } }
    val cur = state.profiles.firstOrNull { it.id == p.id } ?: p
    val color = Color(state.profileColor(cur))
    Box(Modifier.fillMaxSize().background(Color(0xE6000000)), contentAlignment = Alignment.Center) {
        Panel(Modifier.width(880.dp).padding(vertical = 24.dp).trapFocus(), color = t.overlayPanel) {
            Column(Modifier.padding(26.dp).verticalScroll(rememberScrollState())) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    ProfileAvatar(cur.name, cur.avatar, color, 72.dp)
                    Spacer(Modifier.width(18.dp))
                    TitleText("${cur.name}'s avatar", size = TvType.rowTitle)
                    Spacer(Modifier.weight(1f))
                    PillButton("Done", onClick = onDone)
                }
                Spacer(Modifier.height(14.dp))
                TvText("Color", color = t.textMuted)
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.padding(vertical = 8.dp)) {
                    Profile.PALETTE.forEach { c ->
                        AvatarChoice(selected = state.profileColor(cur) == c, onClick = { state.setProfileColor(cur.id, c) }, label = "Color %06X".format(c and 0xFFFFFF)) {
                            Box(Modifier.size(52.dp).clip(CircleShape).background(Color(c)))
                        }
                    }
                }
                val groups = listOf("Initial" to listOf<String?>(null)) + Avatars.GROUPS.map { g -> g to Avatars.ALL.filter { it.group == g }.map { it.id } }
                groups.forEachIndexed { gi, (g, ids) ->
                    TvText(g, color = t.textMuted, modifier = Modifier.padding(top = 10.dp))
                    androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.padding(top = 8.dp)) {
                        ids.forEach { id ->
                            AvatarChoice(selected = cur.avatar == id, onClick = { state.setProfileAvatar(cur.id, id) }, label = "Avatar: " + (Avatars.def(id)?.label ?: "Initial"),
                                modifier = if (gi == 0) Modifier.focusRequester(first) else Modifier) {
                                ProfileAvatar(cur.name, id, color, 72.dp)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AvatarChoice(selected: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier, label: String = "Choice", content: @Composable () -> Unit) {
    val t = theme
    Surface(onClick = onClick, modifier = modifier.a11y(label + if (selected) ", selected" else ""), shape = ClickableSurfaceDefaults.shape(CircleShape),
        colors = ClickableSurfaceDefaults.colors(containerColor = Color.Transparent, focusedContainerColor = Color.Transparent),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1.12f),
        border = ClickableSurfaceDefaults.border(
            border = if (selected) Border(androidx.compose.foundation.BorderStroke(3.dp, Color.White), shape = CircleShape) else Border.None,
            focusedBorder = Border(androidx.compose.foundation.BorderStroke(4.dp, t.focusBorder), shape = CircleShape))) {
        Box(Modifier.padding(4.dp)) { content() }
    }
}

/** The quick switcher: OK on the top-bar avatar, the Hold OK menu, or Settings. Instant; a PIN if set. */
@Composable
fun ProfileSwitcher(state: AppState) {
    val t = theme
    val first = remember { FocusRequester() }
    var pinFor by remember { mutableStateOf<Profile?>(null) }
    androidx.activity.compose.BackHandler(enabled = pinFor == null) { state.profileSwitcher = false }
    // Again when the PIN pad closes: its focus went with it, and Android may give it to the screen underneath (1.48). Asked twice
    // more, a frame apart, unless the viewer has pressed something.
    LaunchedEffect(pinFor == null) {
        val at = me.proctor.shieldplayer.ui.looks.RemoteIdle.presses
        for (n in 0 until 3) {
            if (pinFor != null || (n > 0 && at != me.proctor.shieldplayer.ui.looks.RemoteIdle.presses)) break
            runCatching { first.requestFocus() }; androidx.compose.runtime.withFrameNanos { }
        }
    }
    Box(Modifier.fillMaxSize().background(Color(0xCC000000)), contentAlignment = Alignment.TopEnd) {
        // Review 1.20 S1: the menu is the Cinematic way to Settings, so it scrolls with focus: with many profiles or a large
        // font, Manage profiles and Settings come into view instead of falling off the bottom.
        Panel(Modifier.padding(top = Dims.safeTop + 50.dp, end = Dims.gutter, bottom = Dims.safeTop).width(380.dp).trapFocus(), color = t.overlayPanel) {
            // Review 1.20 B B6: the vertical padding sits outside the scroll, so scrolled content is clipped 20 dp inside the
            // panel's edge instead of running into it.
            Column(Modifier.padding(vertical = 20.dp).verticalScroll(androidx.compose.foundation.rememberScrollState()).padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                TitleText("Profile", size = TvType.rowTitle)
                state.profiles.forEach { p ->
                    val isCur = p.id == state.profile?.id
                    Surface(onClick = { if (isCur) state.profileSwitcher = false else if (state.lockedHere(p)) state.google.locked(p) else if (p.pin.isNotEmpty()) pinFor = p else state.chooseProfile(p) },
                        modifier = Modifier.a11y("Profile: ${p.name}" + if (isCur) ", watching now" else "").fillMaxWidth().let { if (isCur) it.focusRequester(first) else it },
                        shape = ClickableSurfaceDefaults.shape(androidx.compose.foundation.shape.RoundedCornerShape(14.dp)),
                        colors = ClickableSurfaceDefaults.colors(containerColor = Color.Transparent, focusedContainerColor = t.tile, contentColor = t.text, focusedContentColor = t.text),
                        border = ClickableSurfaceDefaults.border(focusedBorder = Border(androidx.compose.foundation.BorderStroke(3.dp, t.focusBorder)))) {
                        Row(Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                            ProfileAvatar(p.name, p.avatar, Color(state.profileColor(p)), 52.dp)
                            Spacer(Modifier.width(14.dp))
                            TvText(p.name + if (p.pin.isNotEmpty()) "  \uD83D\uDD12" else "", weight = if (isCur) t.titleWeight else t.bodyWeight, modifier = Modifier.weight(1f))
                            if (isCur) TvText("Watching", color = t.textMuted, size = TvType.small)
                        }
                    }
                }
                PillButton("Manage profiles", onClick = { state.profileSwitcher = false; state.openProfiles() }, modifier = Modifier.fillMaxWidth())
                // 1.20 minimal pass: the top bar's Settings gear folded in here (Cinematic); every Look reaches it from here too.
                PillButton("Settings", onClick = { state.profileSwitcher = false; state.screen = me.proctor.shieldplayer.Screen.Settings }, modifier = Modifier.fillMaxWidth().probe("profilemenu_settings"))
                // 1.37: the way out of the preview, where people look for an account.
                if (me.proctor.shieldplayer.preview.Preview.active) {
                    val actx = androidx.compose.ui.platform.LocalContext.current
                    PillButton(PreviewWords.SIGN_IN, primary = true, onClick = { actx.findActivity()?.let { me.proctor.shieldplayer.preview.Preview.leave(it) } }, modifier = Modifier.fillMaxWidth())
                }
            }
        }
        pinFor?.let { p -> PinPad("Enter ${p.name}'s PIN", onDone = { pin -> (PinHash.hash(pin, p.id) == p.pin).also { if (it) { pinFor = null; state.chooseProfile(p) } } }, onDismiss = { pinFor = null }) }
    }
}

/** The top bar's "who's watching": avatar and name, tinted with the profile color. OK opens the switcher. */
@Composable
fun ProfileChip(state: AppState, modifier: Modifier = Modifier, compact: Boolean = false) {
    val t = theme
    val p = state.profile ?: return
    val c = Color(state.profileColor(p))
    Surface(onClick = { state.profileSwitcher = true }, modifier = modifier.a11yTarget("Profile: ${p.name}. Switch profile or open Settings"),
        shape = ClickableSurfaceDefaults.shape(androidx.compose.foundation.shape.RoundedCornerShape(50)),
        colors = ClickableSurfaceDefaults.colors(containerColor = c.copy(alpha = 0.22f), focusedContainerColor = c.copy(alpha = 0.45f), contentColor = t.text, focusedContentColor = Color.White),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1.06f),
        border = ClickableSurfaceDefaults.border(border = Border(androidx.compose.foundation.BorderStroke(2.dp, c.copy(alpha = 0.8f))), focusedBorder = Border(androidx.compose.foundation.BorderStroke(3.dp, t.focusBorder)))) {
        Row(Modifier.align(Alignment.Center).padding(start = 4.dp, end = if (compact) 4.dp else 14.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            ProfileAvatar(p.name, p.avatar, c, 32.dp, ring = 2.dp)
            if (!compact) { Spacer(Modifier.width(8.dp)); TvText(p.name, weight = t.titleWeight, size = TvType.small) }
        }
    }
}
