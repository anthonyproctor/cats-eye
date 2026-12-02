package me.proctor.shieldplayer

/**
 * 1.22.1 hotfix (living room, Blade Runner 2099 S1:E1, HEVC with EAC3 to a sound system, 1.22.0): the TV switched to
 * 23.976, the gate stopped waiting 1.5 s after the switch with no HDMI audio drop seen, the drop came 75 ms later, and
 * the movie played the rest of the way with "Audio format not supported (EAC3)". The pure rules that keep a movie from
 * ever ending up silent because of frame rate matching live here, so each is tested (Release1221Test).
 */
object AudioGuard {
    /**
     * Audio needs selecting again: the stream has audio, and either none of it is selected or a track is marked as
     * unplayable (a support flag left from the moment the HDMI audio was away). Each group is (selected, per-track
     * supported). A stream whose audio all plays and is selected is left alone (a re-select is a short audio gap).
     */
    fun needsReselect(groups: List<Pair<Boolean, List<Boolean>>>): Boolean {
        if (groups.isEmpty()) return false
        return groups.none { it.first } || groups.any { g -> g.second.any { !it } }
    }

    /**
     * The HDMI audio came back (and has been quiet [ui.HdmiSettle.AFTER_BACK_MS]): re-select now? Only for a movie or
     * show ([live] false) with a stream loaded; while the start gate holds the sound ([gated]) the gate's own turn-on
     * selects afresh, so nothing is done then.
     */
    fun reselectOnCapsBack(live: Boolean, gated: Boolean, loaded: Boolean, needs: Boolean): Boolean = !live && !gated && loaded && needs

    /** The AudioFormat.ENCODING_* values a passthrough of [mime] can go out as, empty when it decodes here as PCM. */
    fun encodingsFor(mime: String?): Set<Int> = when (mime?.lowercase()) {
        "audio/ac3" -> setOf(5)
        "audio/eac3" -> setOf(6)
        "audio/eac3-joc" -> setOf(18, 6)
        "audio/vnd.dts" -> setOf(7)
        "audio/vnd.dts.hd" -> setOf(8, 7)
        "audio/true-hd" -> setOf(14)
        "audio/ac4" -> setOf(17)
        else -> emptySet()
    }

    /**
     * The HDMI sink, as it last reported itself ([sinkEncodings]; null when it never said), takes one of [mimes] as
     * passthrough: the player calling it unsupported is then the HDMI re-sync's doing, not the stream's. The player side
     * passes the broadcast's list, else what the system says it takes directly now (garage pass: the garage Shield sends
     * no broadcast, and "unknown" blamed the switch for an EAC3 title it never could play). Still unknown (before
     * Android 10): true, so the fallback errs on the side of sound. A sink that doesn't take any of them (the garage TV and EAC3)
     * gets the ordinary "Audio format not supported" and its titles keep matching.
     */
    fun sinkTakes(mimes: List<String?>, sinkEncodings: IntArray?): Boolean {
        if (sinkEncodings == null) return true
        return mimes.any { m -> encodingsFor(m).any { it in sinkEncodings } }
    }
}

/**
 * 1.22.1: after a display mode switch, watches for "Audio format not supported" or an audio sink error. Within
 * [WINDOW_MS] of the switch it re-selects audio up to [MAX_RESELECTS] times, [GAP_MS] apart, once the HDMI audio is
 * quiet; still nothing playable, it asks for the TV's own mode back ([Action.RESTORE]) when the sink does take the
 * format (frame rate matching is to blame), or gives up ([Action.GIVE_UP]: the format isn't playable on this TV at
 * any rate, the ordinary message stands). Pure; the player side calls [step] every few hundred ms.
 */
class AudioWatchdog(val switchAt: Long) {
    enum class Action { NONE, RESELECT, RESTORE, GIVE_UP, RECOVERED }

    var reselects = 0
        private set
    var done = false
        private set
    private var triggeredAt = -1L
    /** A problem was seen inside the window (the watchdog is, or was, at work). */
    val triggered: Boolean get() = triggeredAt >= 0
    private var lastActionAt = -1L

    /**
     * [problem]: no audio can play (the player's "Audio format not supported"). [sinkErrorAt]: the last audio sink error
     * (uptime ms, 0 none). [quiet]: the HDMI audio isn't mid-drop (HdmiSettle says settled). [sinkTakes]:
     * [AudioGuard.sinkTakes] for this stream's audio.
     */
    fun step(now: Long, problem: Boolean, sinkErrorAt: Long, quiet: Boolean, sinkTakes: Boolean): Action {
        if (done) return Action.NONE
        val sinkErr = sinkErrorAt >= switchAt && sinkErrorAt > lastActionAt
        val bad = problem || sinkErr
        if (triggeredAt < 0) {
            if (now - switchAt > WINDOW_MS) { done = true; return Action.NONE }
            if (!bad) return Action.NONE
            triggeredAt = now
        }
        if (!bad) {
            // A re-select made it playable (or the error didn't come back): nothing more to do.
            done = true
            return if (reselects > 0) Action.RECOVERED else Action.NONE
        }
        if (!quiet) return Action.NONE
        if (lastActionAt >= 0 && now - lastActionAt < GAP_MS) return Action.NONE
        if (reselects < MAX_RESELECTS) { reselects++; lastActionAt = now; return Action.RESELECT }
        done = true
        return if (sinkTakes) Action.RESTORE else Action.GIVE_UP
    }

    companion object {
        const val WINDOW_MS = 10_000L
        const val GAP_MS = 1_000L
        const val MAX_RESELECTS = 2
        /** How often the player side calls [step]. */
        const val TICK_MS = 250L
    }
}

/**
 * 1.22.1: titles that lost their sound after a display mode switch on this TV; the next play doesn't switch. Least
 * recently used dropped past [max]. Pure; [NoMatchStore] keeps it in preferences.
 */
class NoMatchMemory(val max: Int = MAX) {
    private val set = LinkedHashMap<String, Long>(16, 0.75f, true)
    fun has(key: String?): Boolean = key != null && set[key] != null
    /** Adds [key]; returns the keys dropped to stay inside [max]. */
    fun add(key: String, at: Long): List<String> {
        if (key.length > RateMemory.MAX_KEY) return emptyList()
        set[key] = at
        val gone = ArrayList<String>()
        while (set.size > max) { val k = set.keys.first(); set.remove(k); gone += k }
        return gone
    }
    fun size() = set.size
    companion object { const val MAX = 200 }
}

object NoMatchStore {
    @Volatile private var one: NoMatchMemory? = null
    private fun p(ctx: android.content.Context) = ctx.getSharedPreferences("framerate_nomatch", android.content.Context.MODE_PRIVATE)

    @Synchronized fun of(ctx: android.content.Context): NoMatchMemory = one ?: NoMatchMemory().also { m ->
        p(ctx).all.mapNotNull { (k, v) -> (v as? Long)?.let { k to it } }.sortedBy { it.second }.forEach { m.add(it.first, it.second) }
        one = m
    }

    @Synchronized fun has(ctx: android.content.Context, key: String?): Boolean = of(ctx).has(key)

    @Synchronized fun add(ctx: android.content.Context, key: String) {
        val m = of(ctx)
        if (m.has(key)) return
        val now = System.currentTimeMillis()
        val e = p(ctx).edit()
        m.add(key, now).forEach { e.remove(it) }
        e.putLong(key, now).apply()
    }
}

/** 1.22.1: which audio output device types are the TV's HDMI (AudioDeviceInfo.TYPE_HDMI, TYPE_HDMI_ARC, TYPE_HDMI_EARC). */
object HdmiOut {
    fun isHdmi(type: Int) = type == 9 || type == 10 || type == 29
}
