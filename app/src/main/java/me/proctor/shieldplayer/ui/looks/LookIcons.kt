package me.proctor.shieldplayer.ui.looks

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import me.proctor.shieldplayer.Tab

/**
 * One small vector icon set for the Looks (UX review #21: no emoji, no Unicode glyphs standing in for icons).
 * Drawn as strokes on a 24-unit grid, the same shapes as the 1.17 mockups. No icon library, no font.
 */
enum class LookIcon { HOME, LIVE, SHOWS, MOVIES, SPORTS, GUIDE, SEARCH, SETTINGS, PLUS, CHECK, PLAY, BACK, PIN, MORE, EYE, USER, PALETTE, SPEAKER, SYNC, INFO, HIDDEN, EPISODES }

fun iconFor(tab: Tab) = when (tab) {
    Tab.HOME -> LookIcon.HOME; Tab.LIVE -> LookIcon.LIVE; Tab.SHOWS -> LookIcon.SHOWS
    Tab.MOVIES -> LookIcon.MOVIES; Tab.SPORTS -> LookIcon.SPORTS; Tab.GUIDE -> LookIcon.GUIDE
}

@Composable
fun LookIconView(icon: LookIcon, color: Color, size: Dp = 22.dp, modifier: Modifier = Modifier) {
    Canvas(modifier.size(size)) { drawIcon(icon, color) }
}

private fun DrawScope.drawIcon(icon: LookIcon, color: Color) {
    val u = size.minDimension / 24f
    val stroke = Stroke(width = 2.2f * u, cap = StrokeCap.Round, join = StrokeJoin.Round)
    fun p(vararg pts: Float, close: Boolean = false) = Path().apply {
        moveTo(pts[0] * u, pts[1] * u)
        var i = 2
        while (i < pts.size) { lineTo(pts[i] * u, pts[i + 1] * u); i += 2 }
        if (close) close()
    }
    fun rect(x: Float, y: Float, w: Float, h: Float, r: Float = 2f) =
        drawRoundRect(color, Offset(x * u, y * u), Size(w * u, h * u), CornerRadius(r * u), style = stroke)
    fun line(x1: Float, y1: Float, x2: Float, y2: Float) = drawLine(color, Offset(x1 * u, y1 * u), Offset(x2 * u, y2 * u), stroke.width, StrokeCap.Round)
    when (icon) {
        LookIcon.HOME -> drawPath(p(3f, 11f, 12f, 4f, 21f, 11f, 21f, 20f, 15f, 20f, 15f, 14f, 9f, 14f, 9f, 20f, 3f, 20f, close = true), color, style = stroke)
        LookIcon.LIVE -> { rect(3f, 6f, 18f, 13f); drawPath(p(8f, 2f, 12f, 6f, 16f, 2f), color, style = stroke) }
        LookIcon.SHOWS -> { rect(3f, 4f, 18f, 16f); line(3f, 9f, 21f, 9f) }
        LookIcon.MOVIES -> { rect(4f, 3f, 16f, 18f); line(8f, 3f, 8f, 21f); line(16f, 3f, 16f, 21f) }
        LookIcon.SPORTS -> {
            drawCircle(color, 9f * u, Offset(12f * u, 12f * u), style = stroke); line(3f, 12f, 21f, 12f)
            drawPath(Path().apply { moveTo(12f * u, 3f * u); cubicTo(15f * u, 6f * u, 15f * u, 18f * u, 12f * u, 21f * u) }, color, style = stroke)
        }
        LookIcon.GUIDE -> { rect(3f, 4f, 18f, 16f); line(3f, 10f, 21f, 10f); line(9f, 4f, 9f, 20f) }
        LookIcon.SEARCH -> { drawCircle(color, 7f * u, Offset(11f * u, 11f * u), style = stroke); line(20f, 20f, 16f, 16f) }
        LookIcon.SETTINGS -> {
            drawCircle(color, 3.2f * u, Offset(12f * u, 12f * u), style = stroke)
            drawCircle(color, 7.4f * u, Offset(12f * u, 12f * u), style = stroke)
            for (k in 0 until 8) {
                val a = Math.toRadians(k * 45.0)
                val c = Math.cos(a).toFloat(); val s = Math.sin(a).toFloat()
                line(12f + 7.4f * c, 12f + 7.4f * s, 12f + 10f * c, 12f + 10f * s)
            }
        }
        LookIcon.PLUS -> { line(12f, 5f, 12f, 19f); line(5f, 12f, 19f, 12f) }
        LookIcon.CHECK -> drawPath(p(5f, 12f, 10f, 17f, 19f, 7f), color, style = stroke)
        LookIcon.PLAY -> drawPath(p(7f, 4f, 20f, 12f, 7f, 20f, close = true), color, style = Fill)
        LookIcon.BACK -> drawPath(p(15f, 5f, 8f, 12f, 15f, 19f), color, style = stroke)
        LookIcon.PIN -> {
            drawPath(p(9f, 3f, 15f, 3f, 14f, 9f, 18f, 13f, 6f, 13f, 10f, 9f, close = true), color, style = stroke)
            line(12f, 13f, 12f, 21f)
        }
        LookIcon.MORE -> for (x in listOf(6f, 12f, 18f)) drawCircle(color, 1.8f * u, Offset(x * u, 12f * u))
        LookIcon.USER -> { drawCircle(color, 4f * u, Offset(12f * u, 8f * u), style = stroke)
            drawPath(Path().apply { moveTo(4f * u, 21f * u); quadraticTo(12f * u, 11f * u, 20f * u, 21f * u) }, color, style = stroke) }
        LookIcon.PALETTE -> { drawCircle(color, 9f * u, Offset(12f * u, 12f * u), style = stroke)
            for ((x, y) in listOf(8f to 9f, 12f to 7f, 16f to 9f, 8.5f to 14f)) drawCircle(color, 1.4f * u, Offset(x * u, y * u)) }
        LookIcon.SPEAKER -> { drawPath(p(4f, 9f, 8f, 9f, 13f, 5f, 13f, 19f, 8f, 15f, 4f, 15f, close = true), color, style = stroke)
            drawPath(Path().apply { moveTo(16f * u, 9f * u); quadraticTo(18.5f * u, 12f * u, 16f * u, 15f * u) }, color, style = stroke)
            drawPath(Path().apply { moveTo(18.5f * u, 6.5f * u); quadraticTo(23f * u, 12f * u, 18.5f * u, 17.5f * u) }, color, style = stroke) }
        LookIcon.SYNC -> { drawArc(color, 200f, 230f, false, Offset(4f * u, 4f * u), Size(16f * u, 16f * u), style = stroke)
            drawPath(p(17f, 3f, 18f, 7f, 14f, 8f), color, style = stroke) }
        // 1.20 (review B H1): the hero's Episodes button, a list like the player's Episodes button (three bullet lines).
        LookIcon.EPISODES -> for (y in listOf(6f, 12f, 18f)) { drawCircle(color, 1.4f * u, Offset(4.5f * u, y * u)); line(9f, y, 21f, y) }
        LookIcon.INFO -> { drawCircle(color, 9f * u, Offset(12f * u, 12f * u), style = stroke); line(12f, 11f, 12f, 17f); drawCircle(color, 1.3f * u, Offset(12f * u, 7.5f * u)) }
        LookIcon.HIDDEN -> {
            drawPath(Path().apply {
                moveTo(2f * u, 12f * u); quadraticTo(12f * u, -1f * u, 22f * u, 12f * u); quadraticTo(12f * u, 25f * u, 2f * u, 12f * u); close()
            }, color, style = stroke)
            line(4f, 20f, 20f, 4f)
        }
        LookIcon.EYE -> {
            drawPath(Path().apply {
                moveTo(2f * u, 12f * u); quadraticTo(12f * u, -1f * u, 22f * u, 12f * u); quadraticTo(12f * u, 25f * u, 2f * u, 12f * u); close()
            }, color, style = stroke)
            drawOval(color, Offset(10.4f * u, 8f * u), Size(3.2f * u, 8f * u), style = stroke)
        }
    }
}
