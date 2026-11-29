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

    /** Pause and rewind live TV (records the channel to a local, size-capped buffer while it plays). */
    fun timeshift(ctx: Context) = p(ctx).getBoolean("timeshift", false)
    fun setTimeshift(ctx: Context, on: Boolean) = p(ctx).edit().putBoolean("timeshift", on).apply()

    val BUFFER_SIZES_MB = listOf(256, 512, 1024, 2048)
    fun timeshiftMb(ctx: Context) = p(ctx).getInt("timeshift_mb", 512).let { if (it in BUFFER_SIZES_MB) it else 512 }
    fun setTimeshiftMb(ctx: Context, mb: Int) = p(ctx).edit().putInt("timeshift_mb", mb).apply()

    /** Picture-in-picture when Home is pressed during live TV. */
    fun autoPip(ctx: Context) = p(ctx).getBoolean("auto_pip", false)
    fun setAutoPip(ctx: Context, on: Boolean) = p(ctx).edit().putBoolean("auto_pip", on).apply()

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
