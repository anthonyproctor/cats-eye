package me.proctor.shieldplayer.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text

/**
 * Built-in profile avatars, drawn as vectors (no images, no network, no characters or team marks).
 * Only the id is stored and synced.
 */
object Avatars {
    data class Def(val id: String, val label: String, val group: String, val bg: Long)

    val ALL = listOf(
        Def("cat.gray", "Gray cat", "Cats", 0xFF2E3A4A), Def("cat.orange", "Orange tabby", "Cats", 0xFF3A2A1E),
        Def("cat.black", "Black cat", "Cats", 0xFF4B3F6B), Def("cat.white", "White cat", "Cats", 0xFF2F5D7C),
        Def("cat.calico", "Calico", "Cats", 0xFF3E4A3A), Def("cat.eye", "Cat's eye", "Cats", 0xFF101820),
        Def("sky.jet", "Jet", "Space and flight", 0xFF1D4E89), Def("sky.rocket", "Rocket", "Space and flight", 0xFF141B3A),
        Def("sky.planet", "Planet", "Space and flight", 0xFF231942), Def("sky.satellite", "Satellite", "Space and flight", 0xFF0F2A3F),
        Def("sky.moon", "Moon and stars", "Space and flight", 0xFF1B1F3B),
        Def("sport.football", "Football", "Sports", 0xFF2F6B3A), Def("sport.basketball", "Basketball", "Sports", 0xFF3A2A4F),
        Def("sport.hockey", "Hockey puck", "Sports", 0xFF6C8EAD), Def("sport.baseball", "Baseball", "Sports", 0xFF7A3B2E),
        Def("sport.golf", "Golf", "Sports", 0xFF3C8D5A),
        Def("nature.mountain", "Mountains", "Nature", 0xFF5B8DB8), Def("nature.lake", "Lake", "Nature", 0xFFE7A35B),
        Def("nature.pine", "Pine tree", "Nature", 0xFF24433A), Def("nature.sun", "Sunrise", "Nature", 0xFF8E3B46),
        Def("mono.blue", "Letter on blue", "Simple", 0xFF4F7DF3), Def("mono.orange", "Letter on orange", "Simple", 0xFFE0703A),
        Def("mono.green", "Letter on green", "Simple", 0xFF3AAE7A), Def("mono.purple", "Letter on purple", "Simple", 0xFFB25FD6),
    )
    val GROUPS = ALL.map { it.group }.distinct()
    fun def(id: String?) = ALL.firstOrNull { it.id == id }
}

/** A round avatar: the picture (or the initial on the profile color), ringed in the profile color. */
@Composable
fun ProfileAvatar(name: String, avatarId: String?, color: Color, size: Dp, modifier: Modifier = Modifier, ring: Dp = 3.dp) {
    val d = Avatars.def(avatarId)
    val bg = when {
        d == null -> color
        d.group == "Simple" -> Color(d.bg)
        else -> Color(d.bg)
    }
    Box(modifier.size(size).clip(CircleShape).background(bg).border(ring, color, CircleShape), contentAlignment = Alignment.Center) {
        if (d == null || d.group == "Simple") {
            Text(name.trim().take(1).uppercase(), color = Color.White, fontSize = (size.value * 0.46f).sp, fontWeight = FontWeight.Bold)
        } else {
            Canvas(Modifier.size(size * 0.78f)) { drawAvatar(d.id) }
        }
    }
}

private fun DrawScope.drawAvatar(id: String) {
    val w = size.width; val h = size.height
    fun p(x: Float, y: Float) = Offset(x * w, y * h)
    when (id) {
        "cat.gray" -> cat(Color(0xFF9AA5B1), Color(0xFF6B7682), stripes = true, eye = Color(0xFF9BE15D))
        "cat.orange" -> cat(Color(0xFFF0A04B), Color(0xFFC46A1C), stripes = true, eye = Color(0xFF7BD389))
        "cat.black" -> cat(Color(0xFF26232B), Color(0xFF151318), stripes = false, eye = Color(0xFFF2C14E))
        "cat.white" -> cat(Color(0xFFF3F1EC), Color(0xFFD7D2C8), stripes = false, eye = Color(0xFF5FB0E8))
        "cat.calico" -> { cat(Color(0xFFF3EDE2), Color(0xFFD9CBB6), stripes = false, eye = Color(0xFF9BE15D))
            drawCircle(Color(0xFFE08A3C), w * 0.14f, p(0.34f, 0.42f)); drawCircle(Color(0xFF2B2622), w * 0.11f, p(0.68f, 0.38f))
            catFace(Color(0xFF9BE15D)) }
        "cat.eye" -> { // the app's cat's-eye: an almond eye with a slit pupil
            val eye = Path().apply { moveTo(0.05f * w, 0.5f * h); quadraticTo(0.5f * w, 0.05f * h, 0.95f * w, 0.5f * h); quadraticTo(0.5f * w, 0.95f * h, 0.05f * w, 0.5f * h); close() }
            drawPath(eye, Color(0xFFF2C14E)); drawCircle(Color(0xFFE8A33D), w * 0.22f, p(0.5f, 0.5f))
            drawOval(Color(0xFF101010), topLeft = p(0.45f, 0.24f), size = Size(w * 0.1f, h * 0.52f))
            drawCircle(Color.White.copy(alpha = 0.8f), w * 0.04f, p(0.58f, 0.38f))
        }
        "sky.jet" -> rotate(-30f) {
            val body = Path().apply { moveTo(0.5f * w, 0.05f * h); lineTo(0.56f * w, 0.3f * h); lineTo(0.95f * w, 0.58f * h); lineTo(0.95f * w, 0.66f * h); lineTo(0.56f * w, 0.56f * h)
                lineTo(0.55f * w, 0.8f * h); lineTo(0.7f * w, 0.92f * h); lineTo(0.7f * w, 0.97f * h); lineTo(0.5f * w, 0.92f * h); lineTo(0.3f * w, 0.97f * h); lineTo(0.3f * w, 0.92f * h)
                lineTo(0.45f * w, 0.8f * h); lineTo(0.44f * w, 0.56f * h); lineTo(0.05f * w, 0.66f * h); lineTo(0.05f * w, 0.58f * h); lineTo(0.44f * w, 0.3f * h); close() }
            drawPath(body, Color(0xFFE6ECF2)); drawOval(Color(0xFF5FB0E8), p(0.47f, 0.14f), Size(w * 0.06f, h * 0.12f))
        }
        "sky.rocket" -> {
            drawCircle(Color.White, w * 0.012f, p(0.15f, 0.2f)); drawCircle(Color.White, w * 0.012f, p(0.85f, 0.3f)); drawCircle(Color.White, w * 0.01f, p(0.2f, 0.75f))
            val flame = Path().apply { moveTo(0.42f * w, 0.78f * h); lineTo(0.5f * w, 1.0f * h); lineTo(0.58f * w, 0.78f * h); close() }
            drawPath(flame, Color(0xFFF2A93B))
            val body = Path().apply { moveTo(0.5f * w, 0.02f * h); quadraticTo(0.7f * w, 0.25f * h, 0.62f * w, 0.78f * h); lineTo(0.38f * w, 0.78f * h); quadraticTo(0.3f * w, 0.25f * h, 0.5f * w, 0.02f * h); close() }
            drawPath(body, Color(0xFFEDEFF3))
            val finL = Path().apply { moveTo(0.38f * w, 0.55f * h); lineTo(0.24f * w, 0.8f * h); lineTo(0.38f * w, 0.76f * h); close() }
            val finR = Path().apply { moveTo(0.62f * w, 0.55f * h); lineTo(0.76f * w, 0.8f * h); lineTo(0.62f * w, 0.76f * h); close() }
            drawPath(finL, Color(0xFFE0457B)); drawPath(finR, Color(0xFFE0457B)); drawCircle(Color(0xFF5FB0E8), w * 0.08f, p(0.5f, 0.35f))
        }
        "sky.planet" -> {
            drawCircle(Color(0xFFE8A33D), w * 0.3f, p(0.5f, 0.5f))
            drawArc(Color(0xFFC97B2A), 200f, 140f, false, p(0.22f, 0.3f), Size(w * 0.56f, h * 0.3f), style = Stroke(w * 0.05f))
            rotate(-20f) { drawOval(Color(0xFFF3E1B8), p(0.04f, 0.42f), Size(w * 0.92f, h * 0.16f), style = Stroke(w * 0.04f)) }
        }
        "sky.satellite" -> rotate(35f) {
            drawRect(Color(0xFF5FB0E8), p(0.04f, 0.4f), Size(w * 0.3f, h * 0.2f)); drawRect(Color(0xFF5FB0E8), p(0.66f, 0.4f), Size(w * 0.3f, h * 0.2f))
            for (x in listOf(0.14f, 0.24f, 0.76f, 0.86f)) drawLine(Color(0xFF1D4E89), p(x, 0.4f), p(x, 0.6f), w * 0.01f)
            drawRoundRect(Color(0xFFD8DDE3), p(0.36f, 0.36f), Size(w * 0.28f, h * 0.28f), CornerRadius(w * 0.04f))
            drawArc(Color(0xFFEDEFF3), 180f, 180f, true, p(0.38f, 0.14f), Size(w * 0.24f, h * 0.2f))
            drawLine(Color(0xFFEDEFF3), p(0.5f, 0.24f), p(0.5f, 0.36f), w * 0.02f)
        }
        "sky.moon" -> {
            drawCircle(Color(0xFFF3E1B8), w * 0.3f, p(0.42f, 0.52f)); drawCircle(Color(0xFF1B1F3B), w * 0.27f, p(0.56f, 0.44f))
            star(p(0.78f, 0.24f), w * 0.07f); star(p(0.82f, 0.62f), w * 0.045f); star(p(0.6f, 0.82f), w * 0.035f)
        }
        "sport.football" -> rotate(-35f) {
            drawOval(Color(0xFF8B4A24), p(0.12f, 0.27f), Size(w * 0.76f, h * 0.46f))
            drawLine(Color.White, p(0.36f, 0.5f), p(0.64f, 0.5f), w * 0.03f)
            for (x in listOf(0.42f, 0.5f, 0.58f)) drawLine(Color.White, p(x, 0.45f), p(x, 0.55f), w * 0.025f)
        }
        "sport.basketball" -> {
            drawCircle(Color(0xFFE07A2C), w * 0.42f, p(0.5f, 0.5f)); val s = Stroke(w * 0.025f)
            drawLine(Color(0xFF3A2010), p(0.08f, 0.5f), p(0.92f, 0.5f), w * 0.025f); drawLine(Color(0xFF3A2010), p(0.5f, 0.08f), p(0.5f, 0.92f), w * 0.025f)
            drawArc(Color(0xFF3A2010), -60f, 120f, false, p(-0.2f, 0.18f), Size(w * 0.64f, h * 0.64f), style = s)
            drawArc(Color(0xFF3A2010), 120f, 120f, false, p(0.56f, 0.18f), Size(w * 0.64f, h * 0.64f), style = s)
        }
        "sport.hockey" -> {
            drawLine(Color(0xFF6B4A2B), p(0.2f, 0.08f), p(0.6f, 0.7f), w * 0.07f, StrokeCap.Round); drawLine(Color(0xFF6B4A2B), p(0.6f, 0.7f), p(0.86f, 0.72f), w * 0.09f, StrokeCap.Round)
            drawOval(Color(0xFF15161A), p(0.18f, 0.66f), Size(w * 0.4f, h * 0.2f)); drawOval(Color(0xFF2C2E36), p(0.18f, 0.62f), Size(w * 0.4f, h * 0.18f))
        }
        "sport.baseball" -> {
            drawCircle(Color(0xFFF7F4EC), w * 0.42f, p(0.5f, 0.5f)); val s = Stroke(w * 0.025f)
            drawArc(Color(0xFFD0342C), -50f, 100f, false, p(-0.18f, 0.2f), Size(w * 0.6f, h * 0.6f), style = s)
            drawArc(Color(0xFFD0342C), 130f, 100f, false, p(0.58f, 0.2f), Size(w * 0.6f, h * 0.6f), style = s)
        }
        "sport.golf" -> {
            drawRect(Color(0xFF7CCB7A), p(0f, 0.74f), Size(w, h * 0.26f)); drawLine(Color.White, p(0.6f, 0.1f), p(0.6f, 0.78f), w * 0.025f)
            val flag = Path().apply { moveTo(0.6f * w, 0.1f * h); lineTo(0.9f * w, 0.2f * h); lineTo(0.6f * w, 0.3f * h); close() }
            drawPath(flag, Color(0xFFE0457B)); drawCircle(Color.White, w * 0.08f, p(0.3f, 0.66f)); drawOval(Color(0xFF1E3B22), p(0.52f, 0.74f), Size(w * 0.16f, h * 0.05f))
        }
        "nature.mountain" -> {
            drawCircle(Color(0xFFF3E1B8), w * 0.08f, p(0.78f, 0.22f))
            val back = Path().apply { moveTo(0f, 0.85f * h); lineTo(0.3f * w, 0.35f * h); lineTo(0.55f * w, 0.85f * h); close() }
            val front = Path().apply { moveTo(0.2f * w, 0.9f * h); lineTo(0.6f * w, 0.2f * h); lineTo(1f * w, 0.9f * h); close() }
            val snow = Path().apply { moveTo(0.6f * w, 0.2f * h); lineTo(0.68f * w, 0.34f * h); lineTo(0.62f * w, 0.32f * h); lineTo(0.56f * w, 0.36f * h); lineTo(0.52f * w, 0.34f * h); close() }
            drawPath(back, Color(0xFF3E5C76)); drawPath(front, Color(0xFF2B4257)); drawPath(snow, Color.White)
        }
        "nature.lake" -> {
            drawCircle(Color(0xFFF7D774), w * 0.16f, p(0.5f, 0.46f))
            val hills = Path().apply { moveTo(0f, 0.58f * h); quadraticTo(0.3f * w, 0.36f * h, 0.55f * w, 0.56f * h); quadraticTo(0.8f * w, 0.42f * h, w, 0.56f * h); lineTo(w, 0.6f * h); lineTo(0f, 0.6f * h); close() }
            drawPath(hills, Color(0xFF3B5B4A)); drawRect(Color(0xFF2F6E9E), p(0f, 0.6f), Size(w, h * 0.4f))
            for (y in listOf(0.7f, 0.8f, 0.9f)) drawLine(Color.White.copy(alpha = 0.6f), p(0.3f, y), p(0.7f, y), w * 0.015f)
        }
        "nature.pine" -> {
            drawRect(Color(0xFF6B4A2B), p(0.46f, 0.76f), Size(w * 0.08f, h * 0.18f))
            for ((y, half) in listOf(0.1f to 0.18f, 0.3f to 0.26f, 0.5f to 0.34f)) {
                val tri = Path().apply { moveTo(0.5f * w, y * h); lineTo((0.5f + half) * w, (y + 0.3f) * h); lineTo((0.5f - half) * w, (y + 0.3f) * h); close() }
                drawPath(tri, Color(0xFF4FA36B))
            }
        }
        "nature.sun" -> {
            drawCircle(Color(0xFFF7B267), w * 0.24f, p(0.5f, 0.62f))
            for (a in 0 until 7) rotate(-90f + (a - 3) * 26f, p(0.5f, 0.62f)) { drawLine(Color(0xFFF7D774), p(0.5f, 0.3f), p(0.5f, 0.18f), w * 0.03f, StrokeCap.Round) }
            drawRect(Color(0xFF4A2030), p(0f, 0.66f), Size(w, h * 0.34f))
        }
    }
}

private fun DrawScope.cat(fur: Color, dark: Color, stripes: Boolean, eye: Color) {
    val w = size.width; val h = size.height
    val earL = Path().apply { moveTo(0.14f * w, 0.42f * h); lineTo(0.18f * w, 0.06f * h); lineTo(0.44f * w, 0.26f * h); close() }
    val earR = Path().apply { moveTo(0.86f * w, 0.42f * h); lineTo(0.82f * w, 0.06f * h); lineTo(0.56f * w, 0.26f * h); close() }
    drawPath(earL, fur); drawPath(earR, fur)
    drawOval(fur, Offset(0.1f * w, 0.2f * h), Size(0.8f * w, 0.72f * h))
    if (stripes) for (x in listOf(0.42f, 0.5f, 0.58f)) drawLine(dark, Offset(x * w, 0.22f * h), Offset(x * w, 0.34f * h), w * 0.035f, StrokeCap.Round)
    catFace(eye)
}

private fun DrawScope.catFace(eye: Color) {
    val w = size.width; val h = size.height
    for (x in listOf(0.34f, 0.66f)) {
        drawOval(eye, Offset((x - 0.07f) * w, 0.46f * h), Size(0.14f * w, 0.12f * h))
        drawOval(Color(0xFF101010), Offset((x - 0.018f) * w, 0.46f * h), Size(0.036f * w, 0.12f * h))
    }
    val nose = Path().apply { moveTo(0.46f * w, 0.64f * h); lineTo(0.54f * w, 0.64f * h); lineTo(0.5f * w, 0.69f * h); close() }
    drawPath(nose, Color(0xFFE88A9A))
    for (s in listOf(-1f, 1f)) for (dy in listOf(-0.02f, 0.03f)) drawLine(Color.White.copy(alpha = 0.7f), Offset((0.5f + s * 0.1f) * w, 0.68f * h), Offset((0.5f + s * 0.36f) * w, (0.66f + dy) * h), w * 0.012f)
}

private fun DrawScope.star(c: Offset, r: Float) {
    val path = Path()
    for (i in 0 until 10) {
        val a = Math.toRadians((i * 36 - 90).toDouble()); val rr = if (i % 2 == 0) r else r * 0.45f
        val pt = Offset(c.x + (rr * Math.cos(a)).toFloat(), c.y + (rr * Math.sin(a)).toFloat())
        if (i == 0) path.moveTo(pt.x, pt.y) else path.lineTo(pt.x, pt.y)
    }
    path.close(); drawPath(path, Color(0xFFF7D774))
}

@Suppress("unused") private val unusedRect = Rect.Zero
