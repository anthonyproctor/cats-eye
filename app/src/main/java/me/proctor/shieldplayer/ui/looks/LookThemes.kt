package me.proctor.shieldplayer.ui.looks

import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import me.proctor.shieldplayer.AccentId
import me.proctor.shieldplayer.LookId
import me.proctor.shieldplayer.ui.AppTheme
import me.proctor.shieldplayer.ui.ThemeId
import me.proctor.shieldplayer.ui.Themes

/**
 * Each Look's palette, from the 1.17 mockups. One focus treatment per Look, used by every shared card and button:
 * a modest scale and a white outline, no glow and no tilt (UX review #14). The accent is the viewer's pick.
 */
object LookThemes {
    fun of(look: LookId, accent: AccentId): AppTheme {
        val a = Color(accent.argb); val on = Color(accent.onArgb)
        val base = Themes.cinema // shared font and shape defaults; every color below is replaced
        return when (look) {
            LookId.CINEMATIC -> base.copy(
                id = ThemeId.CINEMA, look = look,
                background = Brush.verticalGradient(listOf(Color(0xFF0B0C0F), Color(0xFF090A0C))),
                backgroundSolid = Color(0xFF090A0C), glowBlobs = emptyList(),
                panel = Color(0xFF15171B), panelBorder = Color(0x1AFFFFFF), overlayPanel = Color(0xE6090A0C),
                tile = Color(0x24FFFFFF), tileFocused = Color(0x3DFFFFFF), logoBacking = Color(0xFF2A2C31),
                text = Color(0xFFF2F0ED), textMuted = Color(0xFFA9A6A2), accent = a, onAccent = on, favorite = a,
                focusBorder = Color.White, focusBorderWidth = 3.dp, focusScale = 1.0f, glow = Color.Transparent, glowElevation = 0.dp,
                cardRadius = 10.dp, panelRadius = 14.dp, pillRadius = 28.dp,
                titleWeight = FontWeight.ExtraBold, bodyWeight = FontWeight.Medium, titleTracking = (-0.01).em,
            )
            LookId.PILLS -> base.copy(
                id = ThemeId.GLASS, look = look,
                background = Brush.verticalGradient(listOf(Color(0xFF121A1E), Color(0xFF0D1316))),
                backgroundSolid = Color(0xFF0D1316), glowBlobs = emptyList(),
                panel = Color(0x9E0A1013), panelBorder = Color(0x1FFFFFFF), overlayPanel = Color(0xE60A1013),
                tile = Color(0x1FFFFFFF), tileFocused = Color(0x38FFFFFF), logoBacking = Color(0xFF26343A),
                text = Color(0xFFE6EDF0), textMuted = Color(0xFFA9B8BE), accent = a, onAccent = on, favorite = a,
                focusBorder = Color.White, focusBorderWidth = 3.dp, focusScale = 1.08f, glow = Color.Transparent, glowElevation = 0.dp,
                cardRadius = 14.dp, panelRadius = 22.dp, pillRadius = 28.dp,
                titleWeight = FontWeight.SemiBold, bodyWeight = FontWeight.Normal, titleTracking = 0.em, playGlyph = false, widenOnFocus = true,
            )
            LookId.RAIL -> base.copy(
                id = ThemeId.AMBER, look = look,
                background = Brush.verticalGradient(listOf(Color(0xFF14111F), Color(0xFF110F1C))),
                backgroundSolid = Color(0xFF110F1C), glowBlobs = emptyList(),
                panel = Color(0xFF17142A), panelBorder = Color(0x14FFFFFF), overlayPanel = Color(0xEB110F1C),
                tile = Color(0x1FFFFFFF), tileFocused = Color(0x38FFFFFF), logoBacking = Color(0xFF2A2640),
                text = Color(0xFFEDEAF5), textMuted = Color(0xFFB4AFC6), accent = a, onAccent = on, favorite = a,
                focusBorder = Color.White, focusBorderWidth = 3.dp, focusScale = 1.0f, glow = Color.Transparent, glowElevation = 0.dp,
                cardRadius = 14.dp, panelRadius = 20.dp, pillRadius = 12.dp,
                titleWeight = FontWeight.ExtraBold, bodyWeight = FontWeight.Medium, titleTracking = 0.em,
            )
        }
    }
}
