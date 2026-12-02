package me.proctor.shieldplayer.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import me.proctor.shieldplayer.R

/** The three looks. Labels are generic on purpose. */
enum class ThemeId(val label: String, val blurb: String) {
    GLASS("Glass", "Soft and translucent"),
    CINEMA("Cinema", "True black and red"),
    AMBER("Amber", "Charcoal and gold"),
}

/** Every color and size the UI uses. Adding a theme = adding one more of these. */
@Immutable
data class AppTheme(
    val id: ThemeId,
    // Backdrop
    val background: Brush,
    val backgroundSolid: Color,
    val glowBlobs: List<Pair<Color, Float>>, // soft color blobs behind glass panels (color, x position 0..1)
    // Surfaces
    val panel: Color,          // headers, login card, overlay panels
    val panelBorder: Color,    // hairline around panels (transparent for themes without one)
    val overlayPanel: Color,   // panels drawn over video: darker so text stays readable on bright pictures
    val tile: Color,           // channel card fill
    val tileFocused: Color,
    val logoBacking: Color,    // behind channel logos
    // Text and accent
    val text: Color,
    val textMuted: Color,
    val accent: Color,
    val onAccent: Color,
    val favorite: Color,
    // Focus
    val focusBorder: Color,
    val focusBorderWidth: Dp,
    val focusScale: Float,
    val glow: Color,
    val glowElevation: Dp,
    // Shape and size
    val cardRadius: Dp,
    val panelRadius: Dp,
    val pillRadius: Dp,
    val cardWidth: Dp,
    val cardHeight: Dp,
    // Type
    val font: FontFamily,
    val titleWeight: FontWeight,
    val bodyWeight: FontWeight,
    val titleTracking: TextUnit,
    val monogramPalette: List<Color>,
    /** 1.17: the Look this palette belongs to (null for the classic themes). */
    val look: me.proctor.shieldplayer.LookId? = null,
    /** 1.17 Clean pills: a round play button on the focused poster. */
    val playGlyph: Boolean = false,
    /** 1.17 Clean pills (Netflix TV pattern): the focused poster widens into a landscape card. */
    val widenOnFocus: Boolean = false,
)

/**
 * Type scale, from Apple's tvOS text styles at half scale (their 1920 pt canvas = our 960 dp): Title 1 76 pt -> 38,
 * Title 2 57 -> 28, Title 3 48 -> 24, Headline 38 -> 19 (20). Body is held at 20 (Apple's 29 pt Body = 14.5), a
 * deliberate floor for 10 foot legibility. See docs/design/spec.md.
 */
object TvType {
    val hero = 38.sp        // Title 1
    val screenTitle = 28.sp // Title 2
    val rowTitle = 24.sp    // Title 3
    val body = 20.sp
    val card = 20.sp
    val small = 20.sp
    val debug = 16.sp // debug builds only
    /** 1.17: card meta ("38 min left") and chips. Nothing anywhere is smaller than [floor]. */
    val meta = 18.sp
    val floor = 16.sp
}

/** Layout grid from the HIG at half scale: 80/60 pt safe area, 40 pt gaps, 4- and 6-column grids. */
object Dims {
    val gutter = 40.dp      // sides
    /** 1.22.2: browse screens with a top nav (Home, Movies, Shows, Live): Prime Video's ~7% side margin. */
    val browseGutter = 68.dp
    val safeTop = 30.dp
    val gap = 20.dp
    val posterW = 130.dp    // 6 columns
    val posterH = 195.dp
    val episodeW = 240.dp   // between the 3 and 4 column grid
    val episodeH = 135.dp
}

private val Inter = FontFamily(
    Font(R.font.inter_regular, FontWeight.Normal),
    Font(R.font.inter_medium, FontWeight.Medium),
    Font(R.font.inter_semibold, FontWeight.SemiBold),
    Font(R.font.inter_bold, FontWeight.Bold),
    Font(R.font.inter_extrabold, FontWeight.ExtraBold),
)

private val mutedPalette = listOf(
    Color(0xFF3B4A6B), Color(0xFF5B3B6B), Color(0xFF2F5D62), Color(0xFF6B4A3B),
    Color(0xFF3B6B4A), Color(0xFF6B3B4E), Color(0xFF4A4F6B), Color(0xFF5E5A3A),
)

object Themes {
    val glass = AppTheme(
        id = ThemeId.GLASS,
        background = Brush.linearGradient(listOf(Color(0xFF0C1222), Color(0xFF151D36), Color(0xFF1E1830))),
        backgroundSolid = Color(0xFF10172A),
        glowBlobs = listOf(Color(0x553A6FF7) to 0.15f, Color(0x40A855F7) to 0.85f, Color(0x3022D3EE) to 0.55f),
        panel = Color(0x1FFFFFFF),
        panelBorder = Color(0x26FFFFFF),
        overlayPanel = Color(0xB30E1424),
        tile = Color(0x17FFFFFF),
        tileFocused = Color(0x33FFFFFF),
        logoBacking = Color(0x14FFFFFF),
        text = Color(0xFFF5F7FB),
        textMuted = Color(0xFFB4BED0),
        accent = Color(0xFF9CC3FF),
        onAccent = Color(0xFF0B1430),
        favorite = Color(0xFFFFD66B),
        focusBorder = Color(0xE6FFFFFF),
        focusBorderWidth = 2.dp,
        focusScale = 1.08f,
        glow = Color(0x99000000),
        glowElevation = 18.dp,
        cardRadius = 18.dp,
        panelRadius = 24.dp,
        pillRadius = 28.dp,
        cardWidth = 205.dp,
        cardHeight = 115.dp,
        font = Inter,
        titleWeight = FontWeight.SemiBold,
        bodyWeight = FontWeight.Medium,
        titleTracking = (-0.01).em,
        monogramPalette = mutedPalette,
    )

    val cinema = AppTheme(
        id = ThemeId.CINEMA,
        background = Brush.verticalGradient(listOf(Color.Black, Color.Black)),
        backgroundSolid = Color.Black,
        glowBlobs = emptyList(),
        panel = Color(0xFF141414),
        panelBorder = Color.Transparent,
        overlayPanel = Color(0xD9000000),
        tile = Color(0xFF1F1F1F),
        tileFocused = Color(0xFF2B2B2B),
        logoBacking = Color(0xFF262626),
        text = Color.White,
        textMuted = Color(0xFFB3B3B3),
        accent = Color(0xFFE5202E),
        onAccent = Color.White,
        favorite = Color(0xFFE5202E),
        focusBorder = Color.White,
        focusBorderWidth = 3.dp,
        focusScale = 1.10f,
        glow = Color(0xCC000000),
        glowElevation = 12.dp,
        cardRadius = 6.dp,
        panelRadius = 8.dp,
        pillRadius = 6.dp,
        cardWidth = 205.dp,
        cardHeight = 115.dp,
        font = Inter,
        titleWeight = FontWeight.ExtraBold,
        bodyWeight = FontWeight.SemiBold,
        titleTracking = 0.em,
        monogramPalette = listOf(
            Color(0xFF3A1416), Color(0xFF2A2A2A), Color(0xFF401A1D), Color(0xFF333333),
            Color(0xFF4A1E22), Color(0xFF242424), Color(0xFF3D2426), Color(0xFF2E2E2E),
        ),
    )

    val amber = AppTheme(
        id = ThemeId.AMBER,
        background = Brush.verticalGradient(listOf(Color(0xFF232427), Color(0xFF17181A))),
        backgroundSolid = Color(0xFF1B1C1F),
        glowBlobs = emptyList(),
        panel = Color(0xFF2A2B2F),
        panelBorder = Color(0xFF34363B),
        overlayPanel = Color(0xE01B1C1F),
        tile = Color(0xFF2C2D31),
        tileFocused = Color(0xFF3A3B40),
        logoBacking = Color(0xFF33353A),
        text = Color(0xFFEDEDED),
        textMuted = Color(0xFFA6A6A6),
        accent = Color(0xFFE5A00D),
        onAccent = Color(0xFF1B1C1F),
        favorite = Color(0xFFE5A00D),
        focusBorder = Color(0xFFE5A00D),
        focusBorderWidth = 3.dp,
        focusScale = 1.06f,
        glow = Color(0x80000000),
        glowElevation = 10.dp,
        cardRadius = 10.dp,
        panelRadius = 12.dp,
        pillRadius = 22.dp,
        cardWidth = 205.dp,
        cardHeight = 115.dp,
        font = Inter,
        titleWeight = FontWeight.Bold,
        bodyWeight = FontWeight.Medium,
        titleTracking = 0.em,
        monogramPalette = mutedPalette,
    )

    fun of(id: ThemeId) = when (id) {
        ThemeId.GLASS -> glass
        ThemeId.CINEMA -> cinema
        ThemeId.AMBER -> amber
    }

    fun parse(name: String?) = ThemeId.entries.firstOrNull { it.name == name } ?: ThemeId.GLASS
}

val LocalAppTheme = staticCompositionLocalOf { Themes.glass }

val theme: AppTheme
    @Composable get() = LocalAppTheme.current
