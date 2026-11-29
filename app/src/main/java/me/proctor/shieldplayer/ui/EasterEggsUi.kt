package me.proctor.shieldplayer.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import kotlinx.coroutines.launch
import me.proctor.shieldplayer.EasterEggs

/** True for the minute of cat mode on Home: the focused poster gets batted by a paw. */
val LocalCatMode = compositionLocalOf { false }

private val Amber = Color(0xFFFFB000)
private val Teal = Color(0xFF14B8B0)

// ---------------------------------------------------------------- cat mode

/** The card's tilt while a paw bats it: 0 when cat mode is off (no animation runs then). */
@Composable
fun rememberPawWobble(focused: Boolean): Animatable<Float, *>? {
    if (!LocalCatMode.current) return null
    val a = remember { Animatable(0f) }
    LaunchedEffect(focused) {
        if (!focused) { a.snapTo(0f); return@LaunchedEffect }
        kotlinx.coroutines.delay(260) // the paw reaches the card first
        for (deg in listOf(-5f, 3.5f, -2f, 1f, 0f)) a.animateTo(deg, tween(110, easing = FastOutSlowInEasing))
    }
    return a
}

/** A paw that reaches in from the top right corner, taps the card, and pulls back. Drawn inside the card. */
@Composable
fun BoxScope.PawSwipe(focused: Boolean) {
    if (!LocalCatMode.current || !focused) return
    val reach = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        reach.animateTo(1f, tween(280, easing = FastOutSlowInEasing))
        kotlinx.coroutines.delay(220)
        reach.animateTo(0f, tween(360))
    }
    Canvas(Modifier.align(Alignment.TopEnd).size(64.dp).graphicsLayer {
        translationX = (1f - reach.value) * 70.dp.toPx(); translationY = -(1f - reach.value) * 70.dp.toPx(); rotationZ = -35f
    }) { drawPaw(Color(0xFFF2E6D8), Color(0xFFE79AA5)) }
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawPaw(fur: Color, beans: Color) {
    val w = size.width; val h = size.height
    // Leg coming in from the top edge, then the round paw with its toe beans.
    drawRoundRect(fur, topLeft = Offset(w * 0.32f, -h * 0.4f), size = Size(w * 0.36f, h * 0.8f), cornerRadius = androidx.compose.ui.geometry.CornerRadius(w * 0.18f))
    drawCircle(fur, radius = w * 0.26f, center = Offset(w * 0.5f, h * 0.52f))
    drawCircle(beans, radius = w * 0.1f, center = Offset(w * 0.5f, h * 0.58f))
    for ((dx, dy) in listOf(-0.17f to 0.36f, -0.06f to 0.3f, 0.06f to 0.3f, 0.17f to 0.36f)) drawCircle(beans, radius = w * 0.045f, center = Offset(w * (0.5f + dx), h * (0.52f + dy - 0.1f)))
}

/** A cat strolls across the bottom of the screen, nose first, tail up. Not focusable; it walks under everything. */
@Composable
fun BoxScope.CatStroll() {
    val tr = rememberInfiniteTransition(label = "cat")
    val x by tr.animateFloat(-0.15f, 1.15f, infiniteRepeatable(tween(16_000, easing = LinearEasing), RepeatMode.Restart), label = "walk")
    val step by tr.animateFloat(0f, 1f, infiniteRepeatable(tween(520, easing = LinearEasing), RepeatMode.Reverse), label = "step")
    BoxWithConstraints(Modifier.align(Alignment.BottomStart).fillMaxWidth().height(70.dp)) {
        val w = maxWidth
        Canvas(Modifier.offset(x = w * x).size(110.dp, 70.dp)) { drawCat(step) }
    }
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawCat(step: Float) {
    val w = size.width; val h = size.height
    val body = Color(0xFF1C1C22); val eye = Amber
    val bob = (step - 0.5f) * h * 0.03f
    // Tail: a curve up and back.
    val tail = Path().apply { moveTo(w * 0.18f, h * 0.5f + bob); cubicTo(w * 0.02f, h * 0.45f, w * 0.02f, h * 0.1f, w * 0.1f, h * 0.05f) }
    drawPath(tail, body, style = Stroke(width = h * 0.08f, cap = androidx.compose.ui.graphics.StrokeCap.Round))
    // Legs: front and back pairs swing opposite ways.
    val swing = (step - 0.5f) * w * 0.08f
    for ((lx, s) in listOf(0.26f to swing, 0.34f to -swing, 0.62f to -swing, 0.7f to swing)) {
        drawLine(body, Offset(w * lx, h * 0.62f + bob), Offset(w * lx + s, h * 0.96f), strokeWidth = h * 0.075f, cap = androidx.compose.ui.graphics.StrokeCap.Round)
    }
    // Body and head.
    drawOval(body, topLeft = Offset(w * 0.16f, h * 0.36f + bob), size = Size(w * 0.6f, h * 0.32f))
    val hc = Offset(w * 0.8f, h * 0.34f + bob)
    drawCircle(body, radius = h * 0.17f, center = hc)
    for (ex in listOf(-1f, 1f)) {
        val ear = Path().apply {
            moveTo(hc.x + ex * h * 0.15f, hc.y - h * 0.04f); lineTo(hc.x + ex * h * 0.12f, hc.y - h * 0.27f); lineTo(hc.x + ex * h * 0.01f, hc.y - h * 0.13f); close()
        }
        drawPath(ear, body)
    }
    // Amber eyes with slit pupils: the cat's eye.
    for (ex in listOf(-0.065f, 0.065f)) {
        val c = Offset(hc.x + h * ex + h * 0.03f, hc.y - h * 0.01f)
        drawOval(eye, topLeft = Offset(c.x - h * 0.035f, c.y - h * 0.028f), size = Size(h * 0.07f, h * 0.056f))
        drawLine(Color.Black, Offset(c.x, c.y - h * 0.024f), Offset(c.x, c.y + h * 0.024f), strokeWidth = h * 0.012f)
    }
}

// ---------------------------------------------------------------- rain wash

/** A few seconds of amber and teal rain over the screen. It never takes focus or keys; it fades in and away. */
@Composable
fun RainWash(token: Int) {
    if (token == 0) return
    val life = remember(token) { Animatable(0f) }
    var done by remember(token) { mutableStateOf(false) }
    LaunchedEffect(token) { life.animateTo(1f, tween(3_200, easing = LinearEasing)); done = true }
    if (done) return
    val drops = remember(token) {
        val r = java.util.Random(token.toLong())
        List(90) { floatArrayOf(r.nextFloat(), r.nextFloat(), 0.6f + r.nextFloat() * 0.8f, if (r.nextBoolean()) 1f else 0f) }
    }
    val p = life.value
    val alpha = when { p < 0.15f -> p / 0.15f; p > 0.7f -> (1f - p) / 0.3f; else -> 1f }.coerceIn(0f, 1f)
    Canvas(Modifier.fillMaxSize().graphicsLayer { this.alpha = alpha }) {
        drawRect(Brush.verticalGradient(listOf(Teal.copy(alpha = 0.22f), Color.Transparent, Amber.copy(alpha = 0.18f))))
        val len = size.height * 0.07f
        for (d in drops) {
            val x = d[0] * size.width
            val y = ((d[1] + p * 2.2f * d[2]) % 1.1f) * size.height - len
            val c = if (d[3] > 0.5f) Amber else Teal
            rotate(12f, pivot = Offset(x, y)) {
                drawLine(Brush.verticalGradient(listOf(Color.Transparent, c.copy(alpha = 0.75f)), startY = y, endY = y + len), Offset(x, y), Offset(x, y + len), strokeWidth = 2.2f)
            }
        }
    }
}

// ---------------------------------------------------------------- end credits

/** End credits roll up over black. OK or Back ends it; it ends by itself at the bottom. */
@Composable
fun EndCreditsRoll(credits: List<EasterEggs.Credit>, onDone: () -> Unit) {
    val t = theme
    val focus = remember { FocusRequester() }
    val roll = remember { Animatable(0f) }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var okDown by remember { mutableStateOf(false) }
    BackHandler { onDone() }
    LaunchedEffect(Unit) {
        runCatching { focus.requestFocus() }
        roll.animateTo(1f, tween(22_000, easing = LinearEasing))
        onDone()
    }
    BoxWithConstraints(Modifier.fillMaxSize().background(Color.Black).focusRequester(focus).focusable().a11y("End credits. Press OK to close.")
        .onKeyEvent { ev ->
            val ok = ev.key == Key.DirectionCenter || ev.key == Key.Enter || ev.key == Key.NumPadEnter
            // The OK that was held to start the roll lets go here first: only a fresh press ends it.
            if (ok && ev.type == KeyEventType.KeyDown && ev.nativeKeyEvent.repeatCount == 0) okDown = true
            if (ok && ev.type == KeyEventType.KeyUp && okDown) { scope.launch { onDone() }; true } else ev.key != Key.Back
        }) {
        val screenH = maxHeight
        var contentH by remember { mutableStateOf(0) }
        // From just below the screen until the last line has gone off the top.
        Column(Modifier.fillMaxWidth().onSizeChanged { contentH = it.height }
            .graphicsLayer { translationY = screenH.toPx() - roll.value * (screenH.toPx() + contentH) },
            horizontalAlignment = Alignment.CenterHorizontally) {
            credits.forEach { c ->
                Text(c.role, color = if (c.names.isEmpty()) Amber else Color.White.copy(alpha = 0.7f), fontSize = if (c.names.isEmpty()) 24.sp else 20.sp,
                    fontFamily = t.font, textAlign = TextAlign.Center, modifier = Modifier.padding(horizontal = 80.dp))
                c.names.forEach { n -> Text(n, color = Color.White, fontSize = 30.sp, fontFamily = t.font, fontWeight = t.titleWeight, textAlign = TextAlign.Center) }
                Spacer(Modifier.height(34.dp))
            }
        }
    }
}
