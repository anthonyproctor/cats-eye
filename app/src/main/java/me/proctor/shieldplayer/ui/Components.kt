package me.proctor.shieldplayer.ui

import android.text.format.DateFormat
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.requiredHeightIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.focus.focusProperties
import androidx.compose.foundation.focusGroup
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.foundation.focusable
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Border
import androidx.tv.material3.Card
import androidx.tv.material3.CardDefaults
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.Glow
import androidx.tv.material3.Surface
import androidx.tv.material3.Text
import kotlinx.coroutines.delay
import me.proctor.shieldplayer.Channel
import me.proctor.shieldplayer.Monogram
import me.proctor.shieldplayer.rememberLogo
import java.util.Date

/** Full screen backdrop. Glass gets soft color blobs (real blur needs Android 12; the Shield runs 11). */
@Composable
fun Backdrop(modifier: Modifier = Modifier, content: @Composable BoxScope.() -> Unit) {
    val t = theme
    Box(
        modifier
            .fillMaxSize()
            .background(t.backgroundSolid)
            .background(t.background)
            .drawBehind {
                t.glowBlobs.forEachIndexed { i, (color, x) ->
                    val center = Offset(size.width * x, size.height * (if (i % 2 == 0) 0.15f else 0.9f))
                    val r = size.minDimension * 0.75f
                    drawCircle(Brush.radialGradient(listOf(color, Color.Transparent), center, r), r, center)
                }
            },
        content = content,
    )
}

@Composable
fun TvText(
    text: String,
    modifier: Modifier = Modifier,
    size: TextUnit = TvType.body,
    color: Color = theme.text,
    weight: FontWeight = theme.bodyWeight,
    maxLines: Int = 1,
) {
    val t = theme
    Text(
        text = text,
        modifier = modifier,
        color = color,
        fontSize = size,
        fontWeight = weight,
        fontFamily = t.font,
        maxLines = maxLines,
        overflow = TextOverflow.Ellipsis,
        lineHeight = size * 1.25f,
    )
}

@Composable
fun TitleText(text: String, modifier: Modifier = Modifier, size: TextUnit = TvType.screenTitle, color: Color = theme.text, maxLines: Int = 1) {
    val t = theme
    Text(
        text = text,
        modifier = modifier,
        color = color,
        fontSize = size,
        fontWeight = t.titleWeight,
        fontFamily = t.font,
        letterSpacing = t.titleTracking,
        maxLines = maxLines,
        overflow = TextOverflow.Ellipsis,
    )
}

/** Wall clock that follows the TV's 12/24 hour setting and ticks on the minute. */
@Composable
fun ClockText(size: TextUnit = TvType.body, color: Color = theme.text, modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            now = System.currentTimeMillis()
            delay(60_000 - now % 60_000 + 50)
        }
    }
    val text = DateFormat.getTimeFormat(ctx).format(Date(now))
    // Living room review #26: the nav shifted left when 9:59 became 10:00. The clock keeps the width of its widest
    // time (two-digit hour, zeros), so nothing beside it moves.
    // Living room 1.17 item 26: a little air on its left so the time never touches the gear beside it.
    androidx.compose.foundation.layout.Box(modifier.padding(start = 8.dp), contentAlignment = androidx.compose.ui.Alignment.CenterEnd) {
        TvText(ClockWidth.widest(text), size = size, color = Color.Transparent, weight = theme.titleWeight, maxLines = 1)
        TvText(text, size = size, color = color, weight = theme.titleWeight, maxLines = 1)
    }
}

/** The clock's reserved width (living room review #26). Pure so it can be tested. */
object ClockWidth {
    fun widest(time: String): String {
        val z = time.replace(Regex("\\d"), "0")
        return if (Regex("^0[:.]").containsMatchIn(z)) "0$z" else z
    }
}

@Composable
fun formatTime(epochSec: Long): String {
    val ctx = LocalContext.current
    return DateFormat.getTimeFormat(ctx).format(Date(epochSec * 1000))
}

/** Rounded translucent panel (glass) or flat panel (other themes). */
@Composable
fun Panel(
    modifier: Modifier = Modifier,
    radius: Dp = theme.panelRadius,
    color: Color = theme.panel,
    content: @Composable BoxScope.() -> Unit,
) {
    val t = theme
    val shape = RoundedCornerShape(radius)
    Box(modifier.clip(shape).background(color).border(1.dp, t.panelBorder, shape), content = content)
}

/** Focusable pill button. [primary] fills with the accent color. */
@Composable
fun PillButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    primary: Boolean = false,
    selected: Boolean = false,
    leading: (@Composable () -> Unit)? = null,
    /** 1.14: Hold OK (Hide this section in category lists). */
    onLongClick: (() -> Unit)? = null,
    /** 1.19: room above and below the label (the service chips use the Size's slimmer [UiSizes.chipPadV]). */
    padV: Dp = 10.dp,
    /** 1.51: 2 for a label with somebody's name in it, which wraps where one line would be cut. */
    maxLines: Int = 1,
) {
    val t = theme
    val shape = RoundedCornerShape(t.pillRadius)
    // In the Settings options pane the first button takes the menu's Right (PaneEntry).
    val entry = LocalPaneEntry.current
    val isEntry = remember(entry) { entry?.claim() == true }
    Surface(
        onClick = onClick,
        onLongClick = onLongClick,
        modifier = modifier.a11yTarget(text + if (selected) ", selected" else "", minHeight = if (padV < 10.dp) pillMinHeight else MIN_TARGET_DP.dp).pillFloor(TvType.body, padV).probeFocus("pillbtn:$text").then(if (isEntry && entry != null) Modifier.focusRequester(entry.requester) else Modifier),
        shape = ClickableSurfaceDefaults.shape(shape),
        colors = ClickableSurfaceDefaults.colors(
            containerColor = if (primary) t.accent else if (selected) t.tileFocused else t.tile,
            contentColor = if (primary) t.onAccent else t.text,
            focusedContainerColor = if (primary) t.accent else t.text,
            focusedContentColor = if (primary) t.onAccent else t.backgroundSolid,
            pressedContainerColor = t.accent,
            pressedContentColor = t.onAccent,
        ),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1.06f),
        border = ClickableSurfaceDefaults.border(
            border = Border(BorderStroke(if (selected) 2.dp else 1.dp, if (selected) t.accent else t.panelBorder), shape = shape),
            focusedBorder = Border(BorderStroke(t.focusBorderWidth, if (primary) t.focusBorder else Color.Transparent), shape = shape),
        ),
        glow = ClickableSurfaceDefaults.glow(focusedGlow = Glow(t.glow, 10.dp)),
    ) {
        if (leading != null) Row(Modifier.align(Alignment.CenterStart).padding(start = 14.dp), verticalAlignment = Alignment.CenterVertically) { leading() }
        PillLabel(text, TvType.body, t.titleWeight, t.font,
            Modifier.align(if (leading != null) Alignment.CenterStart else Alignment.Center).padding(start = if (leading != null) 46.dp else 13.dp, end = 13.dp, top = padV, bottom = padV), maxLines = maxLines)
    }
}

/**
 * The one way a pill draws its label (PillButton, PrimaryPill, GhostPill). 1.17.0 living room #1 on the Shield:
 * - a `maxLines = 1` label still wraps at a space, so "✓ Medium" in a narrow pill kept "✓" and dropped "Medium" to a
 *   second line that was never drawn. The label never wraps now; it ellipsizes if the pill really is too narrow.
 * - a pill squeezed by a fixed-height parent (the hero's 218 dp column, with the TV's real font and a two-line logo
 *   above it) centred its label in too little room and clipped all but the bottom pixels of "Resume". The pill now
 *   never measures shorter than its label at the TV's font scale (see [pillFloor]).
 * Under the screenshot tests each label reports whether it was cut (UiProbe.values["pill:<text>"]).
 */
@Composable
fun PillLabel(text: String, fontSize: TextUnit, fontWeight: androidx.compose.ui.text.font.FontWeight?, fontFamily: androidx.compose.ui.text.font.FontFamily?,
              modifier: Modifier = Modifier, color: Color = Color.Unspecified, maxLines: Int = 1) {
    val probe = if (!UiProbe.on) Modifier else Modifier.onGloballyPositioned { c ->
        // The label's box inside the pill that clips it: any part outside the pill is cut off on screen.
        val pill = c.parentLayoutCoordinates ?: return@onGloballyPositioned
        val box = pill.localBoundingBoxOf(c, clipBounds = false)
        val cut = box.top < -1f || box.bottom > pill.size.height + 1f || box.left < -1f || box.right > pill.size.width + 1f
        val prior = UiProbe.values["pill:$text"]?.takeIf { it.startsWith("wrapped") || it.startsWith("ellipsized") }
        UiProbe.values["pill:$text"] = prior ?: if (cut) "clipped: label ${box.top.toInt()}..${box.bottom.toInt()} px in a ${pill.size.height} px pill" else "ok"
    }
    Text(text, modifier = modifier.then(probe), color = color, fontSize = fontSize, fontWeight = fontWeight, fontFamily = fontFamily,
        maxLines = maxLines, softWrap = maxLines > 1, overflow = TextOverflow.Ellipsis, textAlign = if (maxLines > 1) androidx.compose.ui.text.style.TextAlign.Center else null,
        onTextLayout = { r ->
            if (UiProbe.on && (r.lineCount > maxLines || r.isLineEllipsized(r.lineCount - 1))) UiProbe.values["pill:$text"] = if (r.lineCount > maxLines) "wrapped" else "ellipsized"
        })
}

/** A pill is never shorter than its one-line label plus [vertical] padding at the TV's font scale (living room #1). */
@Composable
fun Modifier.pillFloor(fontSize: TextUnit, vertical: Dp): Modifier {
    val d = androidx.compose.ui.platform.LocalDensity.current
    val line = with(d) { (fontSize.value * 1.2f * d.fontScale * d.density).toDp() }
    return this.requiredHeightIn(min = line + vertical * 2)
}

/** Logo if it loads, otherwise a two-letter monogram tile. */
@Composable
fun ChannelArt(channel: Channel, modifier: Modifier = Modifier, monogramSize: TextUnit = 34.sp, artPadding: Dp = 14.dp) {
    val t = theme
    // 1.12: a channel with no logo can borrow one from the external guide (fetched under the strict image rules).
    val logo = rememberLogo(channel.logo?.takeIf { it.isNotBlank() } ?: me.proctor.shieldplayer.guide.LogoFill.forChannel(channel))
    Box(modifier, contentAlignment = Alignment.Center) {
        if (logo != null) {
            // Many provider logos are opaque squares (usually white). Fill the tile with the logo's own
            // corner colour so it blends in instead of sitting as a box on the tile.
            val edge = remember(logo) { edgeColor(logo) }
            Box(Modifier.fillMaxSize().background(edge ?: t.logoBacking))
            Image(
                bitmap = logo,
                contentDescription = null,
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize().padding(horizontal = artPadding * 1.4f, vertical = artPadding),
            )
        } else {
            val base = t.monogramPalette[Monogram.colorIndex(channel.name, t.monogramPalette.size)]
            Box(
                Modifier.fillMaxSize().background(
                    Brush.linearGradient(listOf(base, lerpColor(base, Color.Black, 0.35f)))
                )
            )
            Text(
                Monogram.of(channel.name),
                color = Color.White.copy(alpha = 0.92f),
                fontSize = monogramSize,
                fontWeight = FontWeight.Bold,
                fontFamily = t.font,
                maxLines = 1,
            )
        }
    }
}

private fun edgeColor(img: androidx.compose.ui.graphics.ImageBitmap): Color? {
    val b = img.asAndroidBitmap()
    if (b.width < 4 || b.height < 4) return null
    val corners = listOf(b.getPixel(1, 1), b.getPixel(b.width - 2, 1), b.getPixel(1, b.height - 2), b.getPixel(b.width - 2, b.height - 2))
    if (corners.any { (it ushr 24) < 250 }) return null // transparent corners: the logo is a cut-out, keep the theme tile
    val c = corners[0]
    val similar = corners.all { o -> listOf(16, 8, 0).all { sh -> kotlin.math.abs(((o shr sh) and 0xFF) - ((c shr sh) and 0xFF)) < 24 } }
    return if (similar) Color(c) else null
}

private fun lerpColor(a: Color, b: Color, f: Float) = Color(
    red = a.red + (b.red - a.red) * f,
    green = a.green + (b.green - a.green) * f,
    blue = a.blue + (b.blue - a.blue) * f,
    alpha = 1f,
)

/**
 * Channel card: art tile that scales up with a soft shadow on focus, name underneath.
 * OK plays, holding OK toggles favorite.
 */
@Composable
fun ChannelCard(
    channel: Channel,
    isFavorite: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    modifier: Modifier = Modifier,
    onFocused: () -> Unit = {},
    overlay: (@Composable androidx.compose.foundation.layout.BoxScope.() -> Unit)? = null,
) {
    val t = theme
    val shape = RoundedCornerShape(t.cardRadius)
    val interaction = remember { MutableInteractionSource() }
    // Review 1.19 B N7: focus read from the focus system, not interactions (a focus requested before the
    // interaction collector started was missed, so a card opened focused showed no ring at font scale 1.15).
    var focused by remember { mutableStateOf(false) }
    LaunchedEffect(focused) { if (focused) onFocused() }
    val k = LocalChannelScale.current
    Column(Modifier.width(t.cardWidth * k)) {
        Card(
            onClick = onClick,
            onLongClick = onLongClick,
            modifier = modifier.onFocusChanged { focused = it.hasFocus }.a11y("Channel " + listOfNotNull(channel.number?.toString(), channel.name).joinToString(": ") + if (isFavorite) ", favorite" else "")
                .width(t.cardWidth * k).height(t.cardHeight * k).focusRing(focused, t.cardRadius, t.focusScale),
            interactionSource = interaction,
            shape = CardDefaults.shape(shape),
            colors = CardDefaults.colors(containerColor = t.tile, focusedContainerColor = t.tileFocused),
            scale = CardDefaults.scale(focusedScale = t.focusScale),
            border = CardDefaults.border(
                border = Border(BorderStroke(1.dp, t.panelBorder), shape = shape),
                focusedBorder = Border(BorderStroke(t.focusBorderWidth, t.focusBorder), shape = shape),
            ),
            glow = CardDefaults.glow(focusedGlow = Glow(t.glow, t.glowElevation)),
        ) {
            Box(Modifier.fillMaxSize()) {
                ChannelArt(channel, Modifier.fillMaxSize())
                overlay?.invoke(this)
                if (isFavorite) {
                    Box(
                        Modifier.align(Alignment.TopEnd).padding(8.dp).size(28.dp)
                            .clip(CircleShape).background(Color(0x99000000)),
                        contentAlignment = Alignment.Center,
                    ) { Text("★", color = t.favorite, fontSize = 18.sp) }
                }
            }
        }
        Spacer(Modifier.height(if (focused) 14.dp else 10.dp))
        // Number + name: two lines; if that still doesn't fit, the focused card scrolls it (marquee).
        val label = buildAnnotatedString {
            channel.number?.let {
                withStyle(SpanStyle(color = if (focused) t.accent else t.textMuted.copy(alpha = 0.75f))) { append("$it  ") }
            }
            append(channel.name)
        }
        var overflows by remember(channel.streamId) { mutableStateOf(false) }
        Box(Modifier.fillMaxWidth().height(50.dp).padding(horizontal = 2.dp)) {
            if (focused && overflows) {
                Text(
                    label, color = t.text, fontSize = TvType.card, fontWeight = t.titleWeight, fontFamily = t.font,
                    maxLines = 1, softWrap = false,
                    modifier = Modifier.fillMaxWidth().basicMarquee(iterations = Int.MAX_VALUE, initialDelayMillis = 700, velocity = 40.dp),
                )
            } else {
                Text(
                    label,
                    color = if (focused) t.text else t.textMuted,
                    fontSize = TvType.card,
                    fontWeight = if (focused) t.titleWeight else t.bodyWeight,
                    fontFamily = t.font,
                    lineHeight = 24.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    onTextLayout = { if (!focused) overflows = it.hasVisualOverflow },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

/** Single line that scrolls when it doesn't fit (use for focused titles). */
@Composable
fun MarqueeText(
    text: String,
    modifier: Modifier = Modifier,
    size: TextUnit = TvType.body,
    color: Color = theme.text,
    weight: FontWeight = theme.titleWeight,
) {
    val t = theme
    Text(
        text, color = color, fontSize = size, fontWeight = weight, fontFamily = t.font, maxLines = 1, softWrap = false,
        letterSpacing = t.titleTracking,
        modifier = modifier.basicMarquee(iterations = Int.MAX_VALUE, initialDelayMillis = 900, velocity = 40.dp),
    )
}

/** Lets one field hand the keyboard to the next one ("Next" on the TV keyboard). */
class TvFieldState {
    val shell = FocusRequester()
    var editing by mutableStateOf(false)
    // Filled in by TvTextField on every composition, so the on-screen keyboard can type into it.
    var label = ""
    var text: () -> String = { "" }
    var onText: (String) -> Unit = {}
    var password = false
    var action: ImeAction = ImeAction.Next
    var onAction: () -> Unit = {}
    var hint: String? = null
    /** 1.47: the on-screen keyboard stops here (a profile name). */
    var maxLength = 300
    /** 1.17: URL keys (http://, .com, :8080) in the keyboard's top row: addresses, passwords and usernames only. */
    var urlKeys = true
}

/**
 * TV text field in two layers. The outer shell is what the D-pad lands on, so moving between
 * fields never pops the keyboard. OK on the shell starts editing: the inner editor takes focus
 * and the keyboard opens. Up/Down or leaving the field ends editing and returns to the shell.
 */
@Composable
fun TvTextField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
    fieldState: TvFieldState = remember { TvFieldState() },
    password: Boolean = false,
    keyboardType: KeyboardType = KeyboardType.Text,
    imeAction: ImeAction = ImeAction.Next,
    onImeAction: () -> Unit = {},
    keyboard: KeyboardHost? = null,
    revealPassword: Boolean = false,
    label: String? = null,
    keyboardHint: String? = null,
) {
    val t = theme
    val own = keyboard != null && !KeyboardMode.system
    val latestValue = androidx.compose.runtime.rememberUpdatedState(value)
    val latestChange = androidx.compose.runtime.rememberUpdatedState(onValueChange)
    val latestAction = androidx.compose.runtime.rememberUpdatedState(onImeAction)
    fieldState.label = label ?: placeholder.substringBefore(',')
    fieldState.hint = keyboardHint
    fieldState.text = { latestValue.value }
    fieldState.onText = { latestChange.value(it) }
    fieldState.password = password
    fieldState.urlKeys = keyboardType == KeyboardType.Uri || password || fieldState.label.contains("user", ignoreCase = true)
    fieldState.action = imeAction
    fieldState.onAction = { latestAction.value() }
    val typingHere = own && keyboard?.target === fieldState
    LaunchedEffect(typingHere) { if (!typingHere) keyboard?.runPending(fieldState) }
    val kb = LocalSoftwareKeyboardController.current
    val fm = LocalFocusManager.current
    val editor = remember { FocusRequester() }
    var shellFocused by remember { mutableStateOf(false) }
    var editorFocused by remember { mutableStateOf(false) }
    val active = shellFocused || editorFocused || typingHere
    val shape = RoundedCornerShape(minOf(t.pillRadius, 16.dp))

    LaunchedEffect(fieldState.editing, own) {
        if (!fieldState.editing) return@LaunchedEffect
        if (own) {
            kb?.hide()
            keyboard?.open(fieldState)
        } else {
            // One frame first: when switching from the Cats Eye keyboard, its panel must be gone before focus moves.
            androidx.compose.runtime.withFrameNanos { }
            if (runCatching { editor.requestFocus() }.isFailure) runCatching { fieldState.shell.requestFocus() }
            kb?.show()
        }
    }

    fun stopEditing() {
        if (fieldState.editing) {
            kb?.hide()
            runCatching { fieldState.shell.requestFocus() }
            fieldState.editing = false
        }
    }

    Box(
        modifier
            .focusRequester(fieldState.shell)
            .onFocusChanged { shellFocused = it.isFocused }
            .onKeyEvent { ev ->
                val ok = ev.key == Key.DirectionCenter || ev.key == Key.Enter || ev.key == Key.NumPadEnter
                if (ok && ev.type == KeyEventType.KeyUp && shellFocused) { fieldState.editing = true; true } else ok
            }
            .focusable()
            .a11y("Text field: " + (label ?: placeholder) + if (value.isNotEmpty() && !password) ", $value" else "", androidx.compose.ui.semantics.Role.Button)
            .fillMaxWidth()
            .height(60.dp)
            .clip(shape)
            .background(if (active) t.tileFocused else t.tile)
            .border(if (active) t.focusBorderWidth else 1.dp, if (active) t.focusBorder else t.panelBorder, shape)
            .padding(horizontal = 20.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        if (value.isEmpty() && !typingHere) TvText(placeholder, color = t.textMuted.copy(alpha = if (editorFocused) 0.6f else 1f))
        if (own) {
            // Cats Eye keyboard: show the text (dots for a password) with a caret while typing. No editor, so no system IME.
            val shown = if (password && !revealPassword) "\u2022".repeat(value.length) else value
            if (shown.isNotEmpty() || typingHere) androidx.tv.material3.Text(
                shown + if (typingHere) "|" else "", color = t.text, fontSize = TvType.body, fontFamily = t.font,
                fontWeight = t.bodyWeight, maxLines = 1, softWrap = false,
            )
        } else BasicTextField(
            value = value,
            onValueChange = onValueChange,
            modifier = Modifier
                .fillMaxWidth()
                .focusRequester(editor)
                .focusProperties { canFocus = fieldState.editing }
                .onFocusChanged {
                    // Only a real loss of focus ends editing (the first callback, on appearing, is "not focused").
                    val was = editorFocused
                    editorFocused = it.isFocused
                    if (was && !it.isFocused && fieldState.editing && !shellFocused) fieldState.editing = false
                }
                .onPreviewKeyEvent { ev ->
                    if (ev.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                    when (ev.key) {
                        Key.DirectionDown -> { stopEditing(); fm.moveFocus(FocusDirection.Down); true }
                        Key.DirectionUp -> { stopEditing(); fm.moveFocus(FocusDirection.Up); true }
                        Key.DirectionCenter -> { kb?.show(); true }
                        else -> false
                    }
                },
            singleLine = true,
            textStyle = TextStyle(color = t.text, fontSize = TvType.body, fontFamily = t.font, fontWeight = t.bodyWeight),
            cursorBrush = SolidColor(t.accent),
            visualTransformation = if (password) PasswordVisualTransformation() else VisualTransformation.None,
            keyboardOptions = KeyboardOptions(
                keyboardType = if (password) KeyboardType.Password else keyboardType,
                imeAction = imeAction,
                autoCorrectEnabled = false,
            ),
            keyboardActions = KeyboardActions(onAny = {
                stopEditing()
                onImeAction()
            }),
        )
    }
}

@Composable
fun Spinner(size: Dp = 48.dp, color: Color = theme.accent) {
    val angle by rememberInfiniteTransition(label = "spin").animateFloat(
        0f, 360f, infiniteRepeatable(tween(900, easing = LinearEasing), RepeatMode.Restart), label = "a",
    )
    Canvas(Modifier.size(size)) {
        drawArc(color.copy(alpha = 0.2f), 0f, 360f, false, style = Stroke(5.dp.toPx()))
        drawArc(color, angle, 100f, false, style = Stroke(5.dp.toPx(), cap = StrokeCap.Round))
    }
}

/** Bottom-center message pill, e.g. "Added to Favorites". */
/**
 * Living room review #28: "Watching as Sam" drew twice, overlapping, while one screen faded into the next (each
 * screen has its own Toast, and an overlay inside Settings adds another). Only the newest Toast on screen draws.
 */
object ToastHost {
    val owners = androidx.compose.runtime.mutableStateListOf<Any>()
    fun draws(owner: Any): Boolean = owners.lastOrNull() === owner
}

@Composable
fun BoxScope.Toast(message: String?, bottom: Dp = 40.dp) {
    val t = theme
    val owner = androidx.compose.runtime.remember { Any() }
    androidx.compose.runtime.DisposableEffect(owner) { ToastHost.owners += owner; onDispose { ToastHost.owners.remove(owner) } }
    AnimatedVisibility(
        visible = message != null && ToastHost.draws(owner),
        modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = bottom),
        enter = fadeIn() + slideInVertically { it / 2 },
        exit = fadeOut() + slideOutVertically { it / 2 },
    ) {
        Box(
            Modifier.probe("toast").clip(RoundedCornerShape(t.pillRadius)).background(Color(0xE6101010))
                .border(1.dp, t.panelBorder, RoundedCornerShape(t.pillRadius))
                .padding(horizontal = 28.dp, vertical = 14.dp)
        ) { TvText(message ?: "", color = Color.White) }
    }
}

@Composable
fun SectionTitle(text: String, modifier: Modifier = Modifier) {
    TitleText(text, modifier, size = TvType.rowTitle)
}

@Composable
fun HeaderBar(title: String, modifier: Modifier = Modifier, actions: @Composable () -> Unit = {}) {
    Row(
        modifier.fillMaxWidth().padding(start = Dims.gutter, end = Dims.gutter, top = Dims.safeTop, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        TitleText(title, Modifier.weight(1f))
        actions()
        // 1.22.2 (owner: "remove the clock too"): no clock in a screen's top bar.
    }
}


/**
 * Focus ring drawn OUTSIDE the (scaled) card with a gap, so focus stays visible on any artwork, including the
 * white logo tiles most providers use (HIG: the focused item must clearly stand out).
 */
@Composable
fun Modifier.focusRing(focused: Boolean, radius: Dp, scale: Float): Modifier {
    val t = theme
    val alpha by androidx.compose.animation.core.animateFloatAsState(if (focused) 1f else 0f, androidx.compose.animation.core.tween(140), label = "ring")
    return this.drawWithContent {
        drawContent()
        if (alpha > 0f) {
            val gap = 4.dp.toPx()
            val stroke = 3.dp.toPx()
            val ex = size.width * (scale - 1f) / 2f + gap + stroke / 2
            val ey = size.height * (scale - 1f) / 2f + gap + stroke / 2
            drawRoundRect(
                color = t.focusBorder.copy(alpha = alpha * t.focusBorder.alpha),
                topLeft = androidx.compose.ui.geometry.Offset(-ex, -ey),
                size = androidx.compose.ui.geometry.Size(size.width + 2 * ex, size.height + 2 * ey),
                cornerRadius = androidx.compose.ui.geometry.CornerRadius(radius.toPx() + gap + stroke),
                style = Stroke(stroke),
            )
        }
    }
}


/** Fades artwork into whatever is behind it (works on Glass's gradient, unlike painting a solid scrim). */
fun Modifier.fadeMask(leftFadeEnd: Float = 0f, bottomFadeStart: Float = 1f, topFadeEnd: Float = 0f): Modifier =
    this.graphicsLayer { compositingStrategy = androidx.compose.ui.graphics.CompositingStrategy.Offscreen }
        .drawWithContent {
            drawContent()
            if (leftFadeEnd > 0f) drawRect(
                Brush.horizontalGradient(0f to Color.Transparent, leftFadeEnd to Color.Black),
                blendMode = androidx.compose.ui.graphics.BlendMode.DstIn,
            )
            if (bottomFadeStart < 1f || topFadeEnd > 0f) drawRect(
                Brush.verticalGradient(0f to (if (topFadeEnd > 0f) Color.Transparent else Color.Black), topFadeEnd.coerceAtLeast(0.001f) to Color.Black, bottomFadeStart to Color.Black, 1f to Color.Transparent),
                blendMode = androidx.compose.ui.graphics.BlendMode.DstIn,
            )
        }


/** Keeps D-pad focus inside a modal overlay (menus, dialogs, PIN pad): focus can't wander to the screen behind. */
fun Modifier.trapFocus(enabled: Boolean = true): Modifier = this
    // Off while a dialog drawn beside the panel needs focus (1.16.2 M5): a trap here refuses the dialog's request.
    .focusProperties { onExit = { if (enabled) cancelFocusChange() } }
    .focusGroup()


/** The credit line, exactly as written. Shown in Settings > About and quietly on the sign-in screen. */
const val CREDIT = "A Doersam / Proctor Production"


// ---------------------------------------------------------------- accessibility

private val ICON_WORDS = mapOf("\u2315" to "Search", "\u2699" to "Settings", "\u2302" to "Home", "\u25C9" to "Live", "\u25A3" to "Movies",
    "\u25A4" to "Shows", "\u25A6" to "Guide", "\u2261" to "Rows", "\u2630" to "View", "\u23EE" to "Previous", "\u23ED" to "Next",
    "\u232B" to "Delete", "\u21E7" to "Shift", "\u25B6" to "Play", "\u2713" to "On:", "\u2605" to "Favorite", "\u25CE" to "Sports")

/** A spoken label from a visible one: icon glyphs become words, decorations go. */
fun spoken(text: String): String {
    var s = text
    ICON_WORDS.forEach { (g, w) -> s = s.replace(g, " $w ") }
    s = s.replace(Regex("[\\p{So}\\p{Cn}\\uFE0F]"), " ").replace(Regex("\\s+"), " ").trim()
    // "≡ Rows" would read "Rows Rows": an icon word next to the same written word is said once.
    s = s.replace(Regex("(?i)\\b(\\w+)(?: \\1\\b)+"), "$1")
    return s.ifEmpty { text.trim() }
}

/**
 * Every focusable control carries a label (and a role) so TalkBack, uiautomator and accessibility tools can read
 * it: the focused node shows up as focused="true" with this content description.
 */
fun Modifier.a11y(label: String, role: androidx.compose.ui.semantics.Role = androidx.compose.ui.semantics.Role.Button): Modifier =
    this.semantics(mergeDescendants = false) { contentDescription = spoken(label); this.role = role }

/** Compose's minimum interactive size. A control smaller than this gets a larger focusable node around it. */
const val MIN_TARGET_DP = 48

/**
 * [a11y] for a tv-material Surface that can be smaller than [MIN_TARGET_DP] (an icon pill, the profile chip).
 * Below that size Compose wraps the control in a bigger focusable node, so the label sat on a smaller node and
 * tools/a11y_check.py (and TalkBack's focus box) saw an unlabelled control. Holding the control at the minimum
 * keeps the label and the focusable node the same box (1.13 QA item 7).
 */
fun Modifier.a11yTarget(label: String, role: androidx.compose.ui.semantics.Role = androidx.compose.ui.semantics.Role.Button,
                        minHeight: Dp = MIN_TARGET_DP.dp): Modifier =
    this.a11y(label, role).sizeIn(minWidth = MIN_TARGET_DP.dp, minHeight = minHeight)

/**
 * 1.19: the minimum height for a pill in the current Size. Comfortable keeps [MIN_TARGET_DP]; Compact lets a pill be as
 * slim as its label plus its padding (spec 1.19, 36 dp for a hero pill), checked with tools/a11y_check.py on the
 * emulator like the 1.13 fix.
 */
val pillMinHeight: Dp
    @androidx.compose.runtime.Composable get() = if (LocalUiSize.current.compact) 0.dp else MIN_TARGET_DP.dp


/**
 * 1.24 (owner: "yeah build it"): the Update ready chip in every top bar. Shows only when GitHub has a newer release
 * than this app; OK downloads and installs it with the same package, version and signing checks as Settings. It stays
 * until the update is installed, so a missed toast never hides an update.
 */
@Composable
fun UpdateChip(state: me.proctor.shieldplayer.AppState, modifier: Modifier = Modifier) {
    val up = state.updateAvailable ?: return
    PillButton(UpdateWords.chip(up.version, state.updateBusy), onClick = { state.installUpdate() }, primary = true,
        modifier = modifier.probe("updatechip"))
}

object UpdateWords {
    fun chip(version: String, busy: Boolean) = if (busy) "Updating\u2026" else "\u2B06 Update ready: $version"
    /** 1.25: what pressing Update says first: straight to the installer when the download is waiting. */
    fun pressed(version: String, ready: Boolean) = if (ready) "Opening the installer for $version\u2026" else "Downloading $version\u2026"
}

/** 1.25: when the background download waits (pure, for tests): while a channel or a title is playing. */
object UpdatePrefetch {
    fun waitForPlayback(screen: me.proctor.shieldplayer.Screen) = screen is me.proctor.shieldplayer.Screen.Player || screen is me.proctor.shieldplayer.Screen.VodPlayer
}
