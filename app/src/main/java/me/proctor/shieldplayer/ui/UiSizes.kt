package me.proctor.shieldplayer.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import me.proctor.shieldplayer.UiSize

/**
 * 1.19: every size that Settings > Appearance > Size changes, in one place (spec "1.19: woven hero and density").
 * Shared components read these; a Look only places things. Comfortable is 1.18's sizes; Compact shrinks empty space
 * (padding, gaps, the hero, card size) and never words: labels stay 20 sp, meta 18, nothing under [TvType.floor].
 */
@Immutable
data class UiSizes(
    val size: UiSize,
    /** Card size before the View option's S / M / L. */
    val cardBase: Float,
    /** Hero pills (PrimaryPill, GhostPill): padding above and below the 20 sp label, and the round icon button. */
    val pillPadV: Dp,
    val pillPadH: Dp,
    val iconButton: Dp,
    /** Service chips and other PillButtons on browse screens. */
    val chipPadV: Dp,
    /** Season chips (GhostPill small). */
    val smallPadV: Dp,
    /** Rows: the title, and the cards' padding inside a row. */
    val rowTitle: TextUnit,
    val rowTitleTop: Dp,
    val rowCardTop: Dp,
    val rowCardBottom: Dp,
    val rowBottom: Dp,
    /** Cinematic's top bar. */
    val navTop: Dp,
    val navBottom: Dp,
    val tabPadV: Dp,
    val tabUnderlineGap: Dp,
    /** The hero's block (text and buttons) in Cinematic, the hero card in Library rail, Clean pills' header. */
    val heroBlock: Dp,
    val railHeroCard: Dp,
    val pillsHeader: Dp,
    /** Library rail's room above the hero card (it has no top bar). */
    val railTop: Dp,
    /** 1.20: the hero's short form (title with its meta, one line, the buttons), as in Compact. */
    val heroShort: Boolean = false,
) {
    val compact get() = size == UiSize.COMPACT

    /**
     * 1.20: Comfortable's hero on Movies and Shows. These tabs open with focus on the first row and the hero stays up
     * (no jump), so the hero takes the short form: Compact's block plus room for Comfortable's 48 dp pills.
     */
    fun shortHero(): UiSizes = if (compact) this else copy(heroShort = true, heroBlock = COMPACT.heroBlock + 14.dp, railHeroCard = COMPACT.railHeroCard + 14.dp)

    companion object {
        val COMFORTABLE = UiSizes(
            UiSize.COMFORTABLE, cardBase = 1f,
            pillPadV = 12.dp, pillPadH = 24.dp, iconButton = 48.dp, chipPadV = 10.dp, smallPadV = 8.dp,
            rowTitle = 24.sp, rowTitleTop = 6.dp, rowCardTop = 14.dp, rowCardBottom = 12.dp, rowBottom = 8.dp,
            navTop = 22.dp, navBottom = 4.dp, tabPadV = 6.dp, tabUnderlineGap = 4.dp,
            // Clean pills' header: 200 in 1.18; 160 so one whole row shows under it at font scale 1.15 (review 1.19 D7).
            heroBlock = 218.dp, railHeroCard = 236.dp, pillsHeader = 160.dp, railTop = Dims.safeTop,
        )
        val COMPACT = UiSizes(
            UiSize.COMPACT, cardBase = 0.8f,
            pillPadV = 6.dp, pillPadH = 20.dp, iconButton = 36.dp, chipPadV = 5.dp, smallPadV = 4.dp,
            rowTitle = 20.sp /* 1.20: 1.19 had 22 */, rowTitleTop = 0.dp, rowCardTop = 8.dp, rowCardBottom = 8.dp, rowBottom = 0.dp,
            navTop = 12.dp, navBottom = 0.dp, tabPadV = 4.dp, tabUnderlineGap = 2.dp,
            heroBlock = 118.dp, railHeroCard = 140.dp, pillsHeader = 118.dp, railTop = 20.dp,
        )
        fun of(s: UiSize) = if (s == UiSize.COMPACT) COMPACT else COMFORTABLE
    }
}

/**
 * Garage Shield at font scale 1.15 (2026-11-30): the compact hero's fixed block clipped its description line (Cinematic
 * cut the descenders, Library rail half the line). Text grows with the TV's font scale, so the block grows with it:
 * 120 dp per 1.0 of scale above 1.0 (18 dp at 1.15, which keeps the hero zone inside the spec's 198 dp there).
 */
val heroFontExtra: Dp
    @Composable get() = ((androidx.compose.ui.platform.LocalDensity.current.fontScale - 1f).coerceAtLeast(0f) * 120f).dp

/** The current Size's measurements (Comfortable outside a Look, so the classic screens are unchanged). */
val LocalUiSize = compositionLocalOf { UiSizes.COMFORTABLE }

/**
 * Reduced motion: Light mode, or the TV's animator duration scale at 0 (Settings > Accessibility > Remove animations,
 * or the developer option). The hero's slide-away is then instant (spec 1.19).
 */
@Composable
fun rememberReducedMotion(): Boolean {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val light = LocalAppLight.current
    val off = remember { runCatching { android.provider.Settings.Global.getFloat(ctx.contentResolver, android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f }.getOrDefault(false) }
    return light || off
}

/**
 * 1.19: in Compact a slim pill (36 dp) was reported to accessibility services inside a 48 dp touch box, so the
 * focusable node and its label had different bounds (tools/a11y_check.py, on the emulator). A TV has no touch screen:
 * in Compact the touch-target minimum is the control's own size, and the focus box is the pill. Comfortable is as 1.18.
 */
fun tvViewConfiguration(base: androidx.compose.ui.platform.ViewConfiguration, size: UiSize): androidx.compose.ui.platform.ViewConfiguration =
    if (size != UiSize.COMPACT) base else object : androidx.compose.ui.platform.ViewConfiguration by base {
        override val minimumTouchTargetSize: androidx.compose.ui.unit.DpSize get() = androidx.compose.ui.unit.DpSize(0.dp, 0.dp)
    }
