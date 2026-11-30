package me.proctor.shieldplayer

import android.content.Context

/** Live TV settings added in 1.12. All on this device only, in app-private storage. */
object LivePrefs {
    private fun p(ctx: Context) = ctx.getSharedPreferences("live", Context.MODE_PRIVATE)

    /** Open on the last channel watched instead of Home. */
    fun openOnLast(ctx: Context) = p(ctx).getBoolean("open_last", false)
    fun setOpenOnLast(ctx: Context, on: Boolean) = p(ctx).edit().putBoolean("open_last", on).apply()

    fun lastChannel(ctx: Context, key: String): String? = p(ctx).getString("last/$key", null)
    fun setLastChannel(ctx: Context, key: String, streamId: String) {
        if (p(ctx).getString("last/$key", null) == streamId) return // no write when nothing changed
        p(ctx).edit().putString("last/$key", streamId).apply()
    }

    // 1.17 cuts: pause and rewind live TV is gone. Its old keys ("timeshift", "timeshift_mb") are never read.

    /** Settings > Advanced (1.17): the stream info panel on live TV. */
    fun streamInfo(ctx: Context) = p(ctx).getBoolean("stream_info", false)
    fun setStreamInfo(ctx: Context, on: Boolean) = p(ctx).edit().putBoolean("stream_info", on).apply()

    /** Picture-in-picture when Home is pressed during live TV. */
    fun autoPip(ctx: Context) = p(ctx).getBoolean("auto_pip", false)
    fun setAutoPip(ctx: Context, on: Boolean) = p(ctx).edit().putBoolean("auto_pip", on).apply()

    /**
     * 1.18: "Guide off by an hour?" Moves every guide time (XMLTV, the extra guide and the short guide) by whole hours,
     * for providers whose guide is in the wrong time zone. -12 to +12; 0 shows the times as sent. This TV only.
     */
    fun guideShiftHours(ctx: Context) = p(ctx).getInt("guide_shift_h", 0).coerceIn(-GUIDE_SHIFT_MAX, GUIDE_SHIFT_MAX)
    fun setGuideShiftHours(ctx: Context, h: Int) {
        val v = h.coerceIn(-GUIDE_SHIFT_MAX, GUIDE_SHIFT_MAX)
        if (v == guideShiftHours(ctx)) return
        p(ctx).edit().apply { if (v == 0) remove("guide_shift_h") else putInt("guide_shift_h", v) }.apply()
    }
    const val GUIDE_SHIFT_MAX = 12

    /** Plain words for the shift, for Settings. */
    fun guideShiftWords(h: Int) = when {
        h == 0 -> "Guide times as your provider sends them"
        h > 0 -> "Guide times moved $h hour${if (h == 1) "" else "s"} later"
        else -> "Guide times moved ${-h} hour${if (h == -1) "" else "s"} earlier"
    }

    // Per channel: buffer preset and decoder preference.
    fun buffer(ctx: Context, streamId: String) = BufferPreset.parse(p(ctx).getString("buf/$streamId", null))
    fun setBuffer(ctx: Context, streamId: String, b: BufferPreset) =
        p(ctx).edit().apply { if (b == BufferPreset.NORMAL) remove("buf/$streamId") else putString("buf/$streamId", b.name) }.apply()
    fun decoder(ctx: Context, streamId: String) = DecoderPref.parse(p(ctx).getString("dec/$streamId", null))
    fun setDecoder(ctx: Context, streamId: String, d: DecoderPref) =
        p(ctx).edit().apply { if (d == DecoderPref.AUTO) remove("dec/$streamId") else putString("dec/$streamId", d.name) }.apply()
}

/** How much the player buffers before and while it plays (per channel). */
enum class BufferPreset(val label: String, val minMs: Int, val maxMs: Int, val startMs: Int, val rebufferMs: Int) {
    NORMAL("Normal", 15_000, 50_000, 2_500, 5_000),
    FAST("Fast start", 5_000, 20_000, 1_000, 2_000),
    STEADY("Steady (bigger buffer)", 30_000, 90_000, 5_000, 10_000);

    fun next() = entries[(ordinal + 1) % entries.size]

    companion object { fun parse(s: String?) = entries.firstOrNull { it.name == s } ?: NORMAL }
}

/** Which video decoder to try first (per channel). Falls back to the other kind if the first can't start. */
enum class DecoderPref(val label: String) {
    AUTO("Hardware (default)"),
    SOFTWARE("Software first");

    fun next() = entries[(ordinal + 1) % entries.size]

    companion object { fun parse(s: String?) = entries.firstOrNull { it.name == s } ?: AUTO }
}
