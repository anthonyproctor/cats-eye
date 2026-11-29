package me.proctor.shieldplayer.subs

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import androidx.annotation.OptIn
import androidx.media3.common.text.Cue
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.CaptionStyleCompat
import androidx.media3.ui.SubtitleView
import me.proctor.shieldplayer.KeyValue

/** Subtitle settings, stored in the app's private preferences. The API key and login never leave the device except to OpenSubtitles. */
class SubtitleSettings(ctx: Context) {
    private val sp = ctx.applicationContext.getSharedPreferences("subtitles", Context.MODE_PRIVATE)
    val kv = object : KeyValue {
        override fun get(key: String): String? = sp.getString(key, null)
        override fun put(key: String, value: String) { sp.edit().putString(key, value).apply() }
    }

    var apiKey: String
        get() = sp.getString("api_key", "").orEmpty()
        set(v) = sp.edit().putString("api_key", v.trim()).apply()
    var username: String
        get() = sp.getString("os_user", "").orEmpty()
        set(v) { sp.edit().putString("os_user", v.trim()).remove("os_token").apply() }
    var password: String
        get() = sp.getString("os_pass", "").orEmpty()
        set(v) { sp.edit().putString("os_pass", v).remove("os_token").apply() }
    var token: String?
        get() = sp.getString("os_token", null)?.takeIf { System.currentTimeMillis() - sp.getLong("os_token_at", 0) < 23 * 3_600_000L }
        set(v) { sp.edit().putString("os_token", v).putLong("os_token_at", System.currentTimeMillis()).apply() }
    var baseUrl: String
        get() = sp.getString("os_base", OpenSubtitles.BASE) ?: OpenSubtitles.BASE
        set(v) = sp.edit().putString("os_base", v).apply()

    /** Wanted languages, most preferred first. English unless changed. */
    var languages: List<String>
        get() = sp.getString("languages", "en").orEmpty().split(',').map { it.trim() }.filter { it.isNotEmpty() }.ifEmpty { listOf("en") }
        set(v) = sp.edit().putString("languages", v.joinToString(",")).apply()
    val preferred get() = languages.first()

    var autoFetch: Boolean
        get() = sp.getBoolean("auto_fetch", true)
        set(v) = sp.edit().putBoolean("auto_fetch", v).apply()
    var mode: SubMode
        get() = runCatching { SubMode.valueOf(sp.getString("mode", SubMode.FOREIGN.name)!!) }.getOrDefault(SubMode.FOREIGN)
        set(v) = sp.edit().putString("mode", v.name).apply()

    var style: SubStyle
        get() = SubStyle.decode(sp.getString("style", null))
        set(v) = sp.edit().putString("style", v.encode()).apply()

    val hasKey get() = apiKey.isNotBlank()
    val hasLogin get() = username.isNotBlank() && password.isNotEmpty()

    /** For the settings screen: never the key itself. */
    fun maskedKey() = if (apiKey.isBlank()) "Not set" else "Set (••••${apiKey.takeLast(2).map { '•' }.joinToString("")})"

    val quota get() = DownloadQuota(kv)
    val memory get() = SubtitleMemoryStore(kv)
}

/** How subtitles look. Steps rather than free values, so every choice is readable at 10 ft. */
data class SubStyle(
    val size: Int = 1,          // 0 small, 1 medium, 2 large, 3 extra large
    val color: Int = 0,         // index into COLORS
    val box: Boolean = false,
    val boxOpacity: Int = 2,    // 0..3 -> 25, 50, 75, 100 %
    val edge: Int = 1,          // 0 none, 1 outline, 2 drop shadow
    val raised: Boolean = false,
) {
    fun encode() = listOf(size, color, if (box) 1 else 0, boxOpacity, edge, if (raised) 1 else 0).joinToString(",")

    companion object {
        val SIZES = listOf("Small", "Medium", "Large", "XL")
        private val FRACTIONS = floatArrayOf(0.042f, 0.053f, 0.066f, 0.082f)
        val COLORS = listOf("White" to Color.WHITE, "Yellow" to 0xFFFFE14D.toInt(), "Cyan" to 0xFF7FE7FF.toInt(), "Green" to 0xFF8CF08C.toInt())
        val OPACITY = listOf("25%", "50%", "75%", "100%")
        val EDGES = listOf("None", "Outline", "Shadow")

        fun decode(s: String?): SubStyle {
            val p = s?.split(',')?.mapNotNull { it.toIntOrNull() } ?: return SubStyle()
            if (p.size < 6) return SubStyle()
            return SubStyle(p[0].coerceIn(0, 3), p[1].coerceIn(0, COLORS.lastIndex), p[2] == 1, p[3].coerceIn(0, 3), p[4].coerceIn(0, 2), p[5] == 1)
        }
    }

    @OptIn(UnstableApi::class)
    fun applyTo(view: SubtitleView, scale: Float = 1f) {
        val alpha = intArrayOf(64, 128, 191, 255)[boxOpacity]
        val bg = if (box) Color.argb(alpha, 0, 0, 0) else Color.TRANSPARENT
        val edgeType = when (edge) { 1 -> CaptionStyleCompat.EDGE_TYPE_OUTLINE; 2 -> CaptionStyleCompat.EDGE_TYPE_DROP_SHADOW; else -> CaptionStyleCompat.EDGE_TYPE_NONE }
        view.setStyle(CaptionStyleCompat(COLORS[color].second, bg, Color.TRANSPARENT, edgeType, Color.BLACK, Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)))
        view.setApplyEmbeddedStyles(false)
        view.setApplyEmbeddedFontSizes(false)
        view.setFractionalTextSize(FRACTIONS[size] * scale)
        view.setBottomPaddingFraction(if (raised) 0.2f else 0.08f)
    }

    /** A sample line for the live preview in Settings. */
    @OptIn(UnstableApi::class)
    fun previewCue(): Cue = Cue.Builder().setText("This is how subtitles will look.\nTwo lines, from across the room.").build()
}
