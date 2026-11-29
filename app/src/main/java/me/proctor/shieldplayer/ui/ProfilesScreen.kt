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
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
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

private val AVATAR = listOf(Color(0xFF4F7DF3), Color(0xFFE0703A), Color(0xFF3AAE7A), Color(0xFFB25FD6), Color(0xFFD8B13A), Color(0xFF3AA7C9))

/** "Who's watching?": one card per person, plus Add profile. A profile PIN is asked before switching. */
@Composable
fun ProfilesScreen(state: AppState) {
    val t = theme
    val first = remember { FocusRequester() }
    var pinFor by remember { mutableStateOf<Profile?>(null) }
    var adding by remember { mutableStateOf(false) }
    var newName by remember { mutableStateOf("") }
    val keyboard = remember { KeyboardHost() }
    val field = remember { TvFieldState() }
    LaunchedEffect(Unit) { runCatching { first.requestFocus() } }

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().padding(top = 90.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            TitleText("Who's watching?", size = TvType.hero)
            Spacer(Modifier.height(44.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(36.dp)) {
                state.profiles.forEachIndexed { i, p ->
                    ProfileCard(p.name, AVATAR[i % AVATAR.size], locked = p.pin.isNotEmpty(), current = p.id == state.profile?.id,
                        modifier = if (p.id == state.profile?.id || (state.profile == null && i == 0)) Modifier.focusRequester(first) else Modifier) {
                        if (p.pin.isNotEmpty()) pinFor = p else state.chooseProfile(p)
                    }
                }
                ProfileCard("Add profile", t.tile, plus = true) { adding = true; field.editing = true }
            }
            Spacer(Modifier.height(36.dp))
            TvText("Lists, history and where you stopped belong to each person, on every TV.", color = t.textMuted)
            if (adding) {
                Spacer(Modifier.height(24.dp))
                Box(Modifier.width(420.dp)) {
                    TvTextField(newName, { newName = it }, "Name", fieldState = field, keyboard = keyboard, imeAction = ImeAction.Done, label = "Name",
                        onImeAction = { if (newName.isNotBlank()) { val p = state.addProfile(newName); newName = ""; adding = false; state.chooseProfile(p) } })
                }
            }
        }
        pinFor?.let { p ->
            PinPad("Enter ${p.name}'s PIN", onDone = { pin -> (PinHash.hash(pin, p.id) == p.pin).also { if (it) { pinFor = null; state.chooseProfile(p) } } }, onDismiss = { pinFor = null })
        }
        TvKeyboard(keyboard, Modifier.align(Alignment.BottomCenter))
        Toast(state.toast)
    }
}

@Composable
private fun ProfileCard(name: String, color: Color, modifier: Modifier = Modifier, locked: Boolean = false, current: Boolean = false, plus: Boolean = false, onClick: () -> Unit) {
    val t = theme
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Surface(
            onClick = onClick,
            modifier = modifier.size(150.dp),
            shape = ClickableSurfaceDefaults.shape(CircleShape),
            colors = ClickableSurfaceDefaults.colors(containerColor = color, focusedContainerColor = color, contentColor = Color.White, focusedContentColor = Color.White),
            scale = ClickableSurfaceDefaults.scale(focusedScale = 1.1f),
            border = ClickableSurfaceDefaults.border(focusedBorder = Border(androidx.compose.foundation.BorderStroke(4.dp, t.focusBorder), shape = CircleShape)),
            glow = ClickableSurfaceDefaults.glow(focusedGlow = Glow(t.glow, 16.dp)),
        ) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(if (plus) "+" else name.trim().take(1).uppercase(), fontSize = 64.sp, fontFamily = t.font, fontWeight = t.titleWeight)
            }
        }
        Spacer(Modifier.height(14.dp))
        TvText(name + if (locked) "  🔒" else "", weight = if (current) t.titleWeight else t.bodyWeight)
    }
}
