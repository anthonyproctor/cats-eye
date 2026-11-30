package me.proctor.shieldplayer.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import me.proctor.shieldplayer.AppState
import me.proctor.shieldplayer.guide.ExternalEpg
import me.proctor.shieldplayer.guide.Fetch

/**
 * Settings > Guide > Extra guide (1.12 network part). The address is treated like a password: typed into a
 * password field, kept in the vault, and shown afterwards as its host only.
 */
@Composable
fun ExternalEpgSection(state: AppState, keyboard: KeyboardHost) {
    val t = theme
    val ctx = LocalContext.current
    var v by remember { mutableIntStateOf(0) }
    var editing by remember { mutableStateOf(false) }
    var text by remember { mutableStateOf("") }
    val field = remember { TvFieldState() }
    val current = remember(v) { ExternalEpg.url(ctx) }
    val host = Fetch.hostOnly(current)
    TvText(
        if (host == null) "Extra guide: none. Add an XMLTV address to fill channels your provider has no guide or logo for."
        else "Extra guide from $host" + (if (current?.startsWith("http://") == true) " (http: anyone on the way can change it; https is safer)" else ""),
        color = t.textMuted, maxLines = 2, modifier = Modifier.padding(start = Dims.gutter, end = Dims.gutter, top = 10.dp),
    )
    state.guide.extStatus.takeIf { it.isNotEmpty() }?.let { TvText(it, color = t.textMuted, size = TvType.small, maxLines = 2, modifier = Modifier.padding(start = Dims.gutter, end = Dims.gutter, top = 2.dp)) }
    if (editing) {
        PillRow(Modifier.padding(start = Dims.gutter, top = 10.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            TvTextField(text, { text = it.take(2_000) }, "https://…/guide.xml.gz", modifier = Modifier.width(520.dp), fieldState = field, password = true,
                keyboard = keyboard, label = "Extra guide address", imeAction = ImeAction.Done, onImeAction = {})
            PillButton("Save", primary = true, onClick = {
                val err = ExternalEpg.check(text)
                if (err != null) state.showToast(err) else { state.guide.setExternalUrl(text.trim()); text = ""; editing = false; v++; state.showToast("Saved. Updating the guide…") }
            })
            PillButton("Cancel", onClick = { text = ""; editing = false })
        }
    } else {
        PillRow(Modifier.padding(start = Dims.gutter, top = 10.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            PillButton(if (host == null) "Add extra guide…" else "Change extra guide…", onClick = { editing = true })
            if (host != null) PillButton("Remove extra guide", onClick = { state.guide.setExternalUrl(null); v++; state.showToast("Extra guide removed") })
        }
    }
}
