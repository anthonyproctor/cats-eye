@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package me.proctor.shieldplayer

import android.content.Context
import android.media.audiofx.DynamicsProcessing
import android.media.audiofx.LoudnessEnhancer
import android.os.Build
import androidx.media3.common.C
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.audio.AudioSink

/**
 * 1.17 volume leveling (owner: "netflix on the same volume is way louder than ... the iptv app"). Pure math and
 * settings; [AudioLeveler] applies it to a player. Streaming apps master around -24 to -16 LUFS and IPTV often sits
 * well under that, so leveling adds makeup gain behind a gentle compressor and a brick-wall limiter at -1 dBFS.
 */
object AudioLevel {
    enum class Boost(val label: String, val db: Float) { OFF("Off", 0f), NORMAL("Normal", 6f), LOUD("Loud", 9f) }

    /** Per channel (or title): -6 to +6 dB in 3 dB steps. */
    val CHANNEL_STEPS = listOf(-6, -3, 0, 3, 6)
    const val LIMIT_DB = -1f
    const val COMP_THRESHOLD_DB = -24f
    const val COMP_RATIO = 2f

    /** What to apply: gain before the compressor, makeup after it, and whether to use the effect at all. */
    data class Plan(val inputDb: Float, val makeupDb: Float, val compress: Boolean, val limit: Boolean) {
        val active get() = compress || inputDb != 0f || makeupDb != 0f
        /** The LoudnessEnhancer fallback's target gain in millibels (it can only raise, never lower). */
        val enhancerMb: Int get() = ((inputDb + makeupDb).coerceAtLeast(0f) * 100).toInt()
        /** What the fallback can't do with the effect (a cut) goes to the player's volume, as a linear factor. */
        val playerVolume: Float get() = if (inputDb + makeupDb < 0f) Math.pow(10.0, (inputDb + makeupDb) / 20.0).toFloat() else 1f
    }

    fun plan(leveling: Boolean, boost: Boost, channelDb: Int): Plan {
        val ch = channelDb.coerceIn(CHANNEL_STEPS.first(), CHANNEL_STEPS.last()).toFloat()
        return if (leveling) Plan(ch, boost.db, compress = true, limit = true)
        else Plan(ch, 0f, compress = false, limit = ch > 0f) // a raised channel still never clips
    }

    fun nextStep(db: Int): Int = CHANNEL_STEPS[((CHANNEL_STEPS.indexOf(db).takeIf { it >= 0 } ?: CHANNEL_STEPS.indexOf(0)) + 1) % CHANNEL_STEPS.size]
    fun label(db: Int): String = when { db > 0 -> "+$db dB"; db < 0 -> "$db dB"; else -> "0 dB" }

    /** Bitstream to a receiver (AC3, E-AC3, DTS, TrueHD...): the app can't change its level. */
    fun isPassthrough(encoding: Int): Boolean = encoding != C.ENCODING_INVALID && encoding !in PCM
    private val PCM = setOf(C.ENCODING_PCM_8BIT, C.ENCODING_PCM_16BIT, C.ENCODING_PCM_16BIT_BIG_ENDIAN, C.ENCODING_PCM_24BIT, C.ENCODING_PCM_24BIT_BIG_ENDIAN,
        C.ENCODING_PCM_32BIT, C.ENCODING_PCM_32BIT_BIG_ENDIAN, C.ENCODING_PCM_FLOAT)

    // ---------------------------------------------------------------- settings (this TV; channel volume per profile)

    private fun sp(ctx: Context) = ctx.getSharedPreferences("audio", Context.MODE_PRIVATE)
    fun leveling(ctx: Context) = sp(ctx).getBoolean("leveling", true)
    fun setLeveling(ctx: Context, on: Boolean) = sp(ctx).edit().putBoolean("leveling", on).apply()
    fun boost(ctx: Context) = Boost.entries.firstOrNull { it.name == sp(ctx).getString("boost", null) } ?: Boost.NORMAL
    fun setBoost(ctx: Context, b: Boost) = sp(ctx).edit().putString("boost", b.name).apply()
    /** [key]: "l:<channel group's first feed>" or "m:<movie>" / "s:<show>", per profile. */
    fun channelDb(ctx: Context, profile: String?, key: String) = sp(ctx).getInt(chKey(profile, key), 0)
    fun setChannelDb(ctx: Context, profile: String?, key: String, db: Int) {
        val e = sp(ctx).edit(); if (db == 0) e.remove(chKey(profile, key)) else e.putInt(chKey(profile, key), db.coerceIn(-6, 6)); e.apply()
    }
    /** 1.48: a profile matched to a household one keeps its channel volumes. */
    fun moveProfile(ctx: Context, from: String, to: String) {
        val p = sp(ctx); val old = p.all.filterKeys { it.startsWith("vol:$from:") }
        if (old.isEmpty() || from == to) return
        p.edit().apply { old.forEach { (k, v) -> val nk = "vol:$to:" + k.removePrefix("vol:$from:"); if (v is Int && !p.contains(nk)) putInt(nk, v); remove(k) } }.apply()
    }
    fun chKey(profile: String?, key: String) = "vol:${profile ?: "-"}:$key"

    /** Whether the last player to start passed audio through, for Settings > Audio. A player asks its own [AudioLeveler]. */
    @Volatile var passthroughNow = false
}

/**
 * Attaches the leveling to one player: a DynamicsProcessing on its audio session (API 28+), else LoudnessEnhancer.
 * Rebuilt when the session changes (a new track or channel), released with the player, on stop, and when audio
 * goes to a receiver as bitstream. Never more than one effect per player.
 */
class AudioLeveler(private val ctx: Context, private val player: ExoPlayer, private var plan: AudioLevel.Plan) {
    private var dp: DynamicsProcessing? = null
    private var le: LoudnessEnhancer? = null
    private var session = C.AUDIO_SESSION_ID_UNSET
    /** This player is sending surround to a receiver, so its level can't be changed here. */
    var passthrough = false; private set

    private val listener = object : AnalyticsListener {
        override fun onAudioSessionIdChanged(eventTime: AnalyticsListener.EventTime, audioSessionId: Int) { session = audioSessionId; rebuild() }
        override fun onAudioTrackInitialized(eventTime: AnalyticsListener.EventTime, audioTrackConfig: AudioSink.AudioTrackConfig) {
            val p = AudioLevel.isPassthrough(audioTrackConfig.encoding)
            AudioLevel.passthroughNow = p
            if (p != passthrough) { passthrough = p; rebuild() }
        }
    }

    init { player.addAnalyticsListener(listener); session = player.audioSessionId; rebuild() }

    fun update(p: AudioLevel.Plan) { if (p != plan) { plan = p; rebuild() } }

    /** 1.36 multiview: the unheard tile is at volume 0; leveling never turns it back up. */
    var muted = false
        set(v) { field = v; applyVolume() }
    private var baseVolume = 1f
    private fun applyVolume() { player.volume = if (muted) 0f else baseVolume }

    private fun rebuild() {
        releaseEffects()
        baseVolume = 1f
        applyVolume()
        if (passthrough || !plan.active || session == C.AUDIO_SESSION_ID_UNSET || session == 0) return
        runCatching {
            if (Build.VERSION.SDK_INT >= 28) dp = dynamics(session, plan) else throw UnsupportedOperationException()
        }.onFailure {
            // No DynamicsProcessing on this TV: the loudness enhancer raises, the player's volume lowers.
            runCatching { if (plan.enhancerMb > 0) le = LoudnessEnhancer(session).apply { setTargetGain(plan.enhancerMb); enabled = true } }
            baseVolume = plan.playerVolume
            applyVolume()
        }
    }

    @androidx.annotation.RequiresApi(28)
    private fun dynamics(session: Int, p: AudioLevel.Plan): DynamicsProcessing {
        val ch = 2
        val cfg = DynamicsProcessing.Config.Builder(DynamicsProcessing.VARIANT_FAVOR_FREQUENCY_RESOLUTION, ch,
            false, 0, p.compress, 1, false, 0, p.limit).build()
        val d = DynamicsProcessing(0, session, cfg)
        for (c in 0 until ch) {
            d.setInputGainbyChannel(c, p.inputDb)
            if (p.compress) d.setMbcBandByChannelIndex(c, 0, DynamicsProcessing.MbcBand(true, 20_000f, 10f, 200f,
                AudioLevel.COMP_RATIO, AudioLevel.COMP_THRESHOLD_DB, 6f, -90f, 1f, 0f, p.makeupDb))
            if (p.limit) d.setLimiterByChannelIndex(c, DynamicsProcessing.Limiter(true, true, 0, 1f, 60f, 10f, AudioLevel.LIMIT_DB, 0f))
        }
        d.enabled = true
        return d
    }

    private fun releaseEffects() {
        dp?.let { runCatching { it.enabled = false; it.release() } }; dp = null
        le?.let { runCatching { it.enabled = false; it.release() } }; le = null
    }

    /** Off screen (ON_STOP): no effect held; [resume] builds it again. */
    fun pause() = releaseEffects()
    fun resume() = rebuild()

    /** With the player's release, on stop, or when the screen goes. Safe to call twice. */
    fun release() { releaseEffects(); runCatching { player.removeAnalyticsListener(listener) } }
}
