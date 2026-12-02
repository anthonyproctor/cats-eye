package me.proctor.shieldplayer

import android.app.Activity
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Frame rate matching (1.15). Switches the TV's refresh rate to suit the video, the way Kodi does: 23.976 or 24 Hz
 * for films, 50 for European feeds, 59.94 or 60 for US TV and sports. The resolution stays as it is; only modes the
 * display lists are ever asked for. Everything in this object is pure and unit tested.
 */
object FrameRates {
    /** The stream's declared rate, snapped, or null when it declares none (then the picture is measured). */
    fun declared(frameRate: Float): Float? = frameRate.takeIf { it > 1f && it.isFinite() }?.let { snap(it) }

    /** The broadcast and film rates a source is snapped to. */
    val STANDARD = listOf(23.976f, 24f, 25f, 29.97f, 30f, 47.952f, 48f, 50f, 59.94f, 60f, 100f, 119.88f, 120f)

    /** A measured or declared rate further than this (relative) from every standard rate is not trusted. */
    const val SNAP_TOLERANCE = 0.015f

    /** Two refresh rates count as the same when this close (relative): 23.976 and 24 differ by 0.1 %, so they never do. */
    const val MODE_TOLERANCE = 0.0005f

    /** One display mode, as `Display.Mode` describes it (kept plain so the choice can be tested off the device). */
    data class Mode(val id: Int, val width: Int, val height: Int, val refresh: Float)

    /** The standard rate nearest [fps], or null when [fps] is unknown or too far from all of them. */
    fun snap(fps: Float): Float? {
        if (fps.isNaN() || fps <= 1f) return null
        val best = STANDARD.minBy { abs(it - fps) / it }
        return if (abs(best - fps) / best <= SNAP_TOLERANCE) best else null
    }

    fun same(a: Float, b: Float) = abs(a - b) / b <= MODE_TOLERANCE

    /**
     * What the display should run at for a source of [fps]. Interlaced video (1080i at 29.97 is 59.94 fields a
     * second) asks for twice its frame rate. Null means "leave the display alone".
     */
    fun wanted(fps: Float, interlaced: Boolean): Float? {
        val s = snap(fps) ?: return null
        // Only broadcast rates are ever interlaced (25 and 29.97 or 30 frames); film rates are left alone.
        return if (interlaced && (same(s, 25f) || same(s, 29.97f) || same(s, 30f))) snap(s * 2) else s
    }

    /**
     * The mode to switch to: same resolution as [current], refresh equal to the wanted rate, or failing that an
     * exact whole multiple of it (25 on a 50 Hz mode, 23.976 on 47.952). Never a near miss: 24 on a 23.976 mode
     * would skip a frame every 42 seconds, so it is no match. Null when no listed mode fits, or [current] already does.
     */
    fun choose(modes: List<Mode>, current: Mode, fps: Float, interlaced: Boolean): Mode? {
        val want = wanted(fps, interlaced) ?: return null
        val sameSize = modes.filter { it.width == current.width && it.height == current.height }
        if (sameSize.isEmpty()) return null
        if (same(current.refresh, want)) return null
        sameSize.firstOrNull { same(it.refresh, want) }?.let { return it }
        // Whole multiples, lowest first (2x before 3x, 4x, 5x): repeats each frame evenly.
        for (k in 2..5) {
            val m = want * k
            if (same(current.refresh, m)) return null
            sameSize.firstOrNull { same(it.refresh, m) }?.let { return it }
        }
        return null
    }

    /**
     * Live TV with no declared interlace flag: 1080 or SD lines at 25 or 29.97 frames is almost always a field-based
     * broadcast (1080i50, 1080i59.94, 576i, 480i). Showing it at the field rate is also right for the rare
     * progressive feed, since every frame is repeated evenly.
     */
    fun presumedInterlaced(live: Boolean, height: Int, fps: Float): Boolean {
        if (!live) return false
        val s = snap(fps) ?: return false
        val lines = height in 1070..1090 || height in 470..490 || height in 570..580
        return lines && (same(s, 25f) || same(s, 29.97f) || same(s, 30f))
    }

    /** Text for the short note shown on a switch: "23.976 Hz", "50 Hz". */
    fun label(hz: Float): String {
        val r = (hz * 1000).roundToInt() / 1000f
        return (if (r % 1f == 0f) r.toInt().toString() else "%.3f".format(r).trimEnd('0').trimEnd('.')) + " Hz"
    }
}

/**
 * Measures a live stream's frame rate from the presentation times of the first rendered frames (about a second of
 * video), for streams that don't declare one. Thread safe: frames arrive on the playback thread.
 */
class FpsEstimator(private val frames: Int = 40) {
    private val pts = LongArray(frames + 1)
    private var n = 0
    @Volatile var result: Float? = null; private set

    /** A frame of this stream has been released for display (the picture has started). */
    @Volatile var sawFrame = false; private set

    @Synchronized fun reset() { n = 0; result = null; sawFrame = false }

    /** Feed each rendered frame's presentation time (microseconds). Returns the rate once it is known. */
    @Synchronized fun onFrame(presentationUs: Long): Float? {
        sawFrame = true
        if (result != null) return result
        if (n > 0 && presentationUs <= pts[n - 1]) { n = 0 } // a seek or discontinuity: start over
        pts[n++] = presentationUs
        if (n > frames) { result = estimate(pts.copyOf(n)); n = 0 }
        return result
    }

    companion object {
        /**
         * Mean frame interval after dropping gaps (a dropped frame or a stall shows as a jump of two or more
         * intervals). Snapped to a standard rate, or null when the timing is too uneven to trust.
         */
        fun estimate(times: LongArray): Float? {
            if (times.size < 6) return null
            val d = (1 until times.size).map { times[it] - times[it - 1] }.filter { it > 0 }.sorted()
            if (d.isEmpty()) return null
            val median = d[d.size / 2]
            val kept = d.filter { it in (median * 0.6).toLong()..(median * 1.4).toLong() }
            if (kept.size < d.size / 2) return null
            val mean = kept.average()
            return FrameRates.snap((1_000_000.0 / mean).toFloat())
        }
    }
}

/** Settings > Picture: frame rate matching (Off, On, On for movies and shows only) and grouping duplicate feeds. */
enum class RateMatch(val label: String) {
    OFF("Off"), ON("On"), VOD_ONLY("Movies and shows only");

    fun next() = entries[(ordinal + 1) % entries.size]
    fun applies(live: Boolean) = this == ON || (this == VOD_ONLY && !live)

    /**
     * 1.19.1 (living room, Anthony: a black blip zapping to a UK 50 Hz channel): every mode switch is an HDMI re-sync (the
     * TV goes dark for a second and the HDMI audio device drops and comes back), so live TV no longer switches by
     * default. Only the default changes: a saved choice (On included) is kept as it is.
     * 1.22.1 (owner): every switch blacks the screen out for a moment, at the start and again at the stop, so the default
     * is Off. A TV that saved a choice keeps it; one that never changed the setting now stays at the TV's own rate.
     */
    companion object {
        val DEFAULT = OFF
        fun parse(s: String?) = entries.firstOrNull { it.name == s } ?: DEFAULT
    }
}

object PicturePrefs {
    private fun p(ctx: Context) = ctx.getSharedPreferences("picture", Context.MODE_PRIVATE)
    fun rateMatch(ctx: Context) = RateMatch.parse(p(ctx).getString("rate_match", null))
    fun setRateMatch(ctx: Context, m: RateMatch) = p(ctx).edit().putString("rate_match", m.name).apply()
    fun groupFeeds(ctx: Context) = p(ctx).getBoolean("group_feeds", true)
    fun setGroupFeeds(ctx: Context, on: Boolean) = p(ctx).edit().putBoolean("group_feeds", on).apply()
}

/**
 * Applies a chosen mode to the activity's window and puts the TV back afterwards. One per process: the live and
 * movie players share it, so going from one to the other at the same rate never re-switches. A restore waits a
 * moment ([RESTORE_GRACE_MS]) so leaving the player for the guide and coming straight back doesn't flap the TV;
 * going to the background restores at once.
 */
/**
 * Which mode this process last asked for, and on which window (1.16.2, review M9). A finished activity can't be
 * restored (its window is gone), which used to leave the old id behind: a reopened Cats Eye playing the same rate
 * then skipped the switch. The id now counts only for the window it was set on, and a restore always clears it.
 */
internal class AppliedMode {
    var id = 0; private set
    private var owner: java.lang.ref.WeakReference<Any>? = null
    fun needsSwitch(pick: Int, window: Any): Boolean = pick != id || owner?.get() !== window
    fun set(pick: Int, window: Any) { id = pick; owner = java.lang.ref.WeakReference(window) }
    fun clear() { id = 0; owner = null }
}

object DisplayModeMatcher {
    const val RESTORE_GRACE_MS = 2_500L
    /** 1.22 item 7b: a matched mode held after a movie or show closes goes back after this long with nothing playing. */
    const val IDLE_RESTORE_MS = 10 * 60_000L
    private val main = Handler(Looper.getMainLooper())
    private val applied = AppliedMode() // id 0: no preference (the TV's own mode)
    private var appliedHz = 0f
    private var noted = false
    private var pendingRestore: Runnable? = null
    /** 1.19.1: how many times this process has switched the TV's mode (each is an HDMI re-sync; the players re-check audio after one). */
    @Volatile var switches = 0
        private set
    /** When the last switch was asked for (uptime ms), for the HDMI settle wait (1.22 item 6). */
    @Volatile var lastSwitchAt = 0L
        private set

    /** A mode other than the TV's own is applied now. */
    val holding: Boolean get() = applied.id != 0
    /**
     * Review 1.22 #2: the applied mode was asked for by a movie or show (held until navigation, item 7b). Live TV's
     * mode keeps its 2.5 s grace instead, so a trip to the guide and back to live doesn't switch twice.
     */
    @Volatile var forTitle = false
        private set

    fun modes(a: Activity): Pair<List<FrameRates.Mode>, FrameRates.Mode>? = runCatching {
        @Suppress("DEPRECATION")
        val d = (if (Build.VERSION.SDK_INT >= 30) a.display else a.windowManager.defaultDisplay) ?: return null
        val all = d.supportedModes.map { FrameRates.Mode(it.modeId, it.physicalWidth, it.physicalHeight, it.refreshRate) }
        val cur = d.mode.let { FrameRates.Mode(it.modeId, it.physicalWidth, it.physicalHeight, it.refreshRate) }
        all to cur
    }.getOrNull()

    /**
     * Matches the display to [fps]. Returns the note to show ("Matching 23.976 Hz") the first time this app run
     * switches, else null. Main thread only. [why] goes to the problem log with the switch.
     */
    fun match(a: Activity, fps: Float, interlaced: Boolean, why: String = "", title: Boolean = false): String? {
        pendingRestore?.let { main.removeCallbacks(it) }; pendingRestore = null
        val (modes, cur0) = modes(a) ?: return null
        // A mode this app already asked for may not be live yet (the TV is still re-syncing): count the asked one.
        val cur = if (applied.id != 0) modes.firstOrNull { it.id == applied.id } ?: cur0 else cur0
        val pick = FrameRates.choose(modes, cur, fps, interlaced)
        // Review 1.22 A-N1: a mode already applied (live's, in its grace) that suits the title becomes the title's, so
        // navigating away from the title restores it.
        if (title && applied.id != 0 && (pick == null || !applied.needsSwitch(pick.id, a))) forTitle = true
        if (pick == null || !applied.needsSwitch(pick.id, a)) return null
        if (!setPreferred(a, pick.id)) return null
        applied.set(pick.id, a)
        appliedHz = pick.refresh
        forTitle = title
        switches++
        lastSwitchAt = android.os.SystemClock.uptimeMillis()
        // Review 1.22 A-N8: the entry names the mode asked for (the TV hasn't changed yet).
        ProblemLog.add(ProblemLog.Kind.DISPLAY, "Display mode switch to ${FrameRates.label(pick.refresh)}" + (if (why.isNotEmpty()) " ($why)" else ""),
            mode = "${pick.width}x${pick.height} @ ${FrameRates.label(pick.refresh).removeSuffix(" Hz")} (asked)")
        if (noted) return null
        noted = true
        return "Matching " + FrameRates.label(pick.refresh)
    }

    /** Playback stopped: back to the TV's own mode, after a short grace unless [now]. [why] goes to the problem log. */
    fun restore(a: Activity, now: Boolean = false, why: String = "") {
        if (applied.id == 0) return
        pendingRestore?.let { main.removeCallbacks(it) }
        // Cleared even when the window can't take it (finishing): that window's preference dies with it (M9).
        val r = Runnable {
            pendingRestore = null
            if (applied.id != 0) {
                setPreferred(a, 0); applied.clear(); forTitle = false
                lastSwitchAt = android.os.SystemClock.uptimeMillis()
                ProblemLog.add(ProblemLog.Kind.DISPLAY, "Display mode back to the TV's own" + (if (why.isNotEmpty()) " ($why)" else "") + " from ${FrameRates.label(appliedHz)}")
            }
        }
        if (now) r.run() else { pendingRestore = r; main.postDelayed(r, RESTORE_GRACE_MS) }
    }

    /**
     * 1.22 item 7b: a movie or show closed. The matched mode stays while the viewer is on that title's page (going back
     * in at the same rate is then no switch at all); [DisplayHold.onScreen] restores it at the next navigation away,
     * and it goes back by itself after [IDLE_RESTORE_MS] with nothing playing.
     */
    fun holdAfterPlayback(a: Activity) {
        if (applied.id == 0) return
        pendingRestore?.let { main.removeCallbacks(it) }
        val r = Runnable { pendingRestore = null; restore(a, now = true, why = "10 minutes with nothing playing") }
        pendingRestore = r
        main.postDelayed(r, IDLE_RESTORE_MS)
    }

    /** A new stream is starting: keep the current mode for now (it may be the same rate), but cancel a pending restore. */
    fun hold() { pendingRestore?.let { main.removeCallbacks(it) }; pendingRestore = null }

    private fun setPreferred(a: Activity, id: Int): Boolean = runCatching {
        if (a.isFinishing || a.isDestroyed) return false
        val w = a.window ?: return false
        val lp = w.attributes
        if (lp.preferredDisplayModeId == id) return true
        lp.preferredDisplayModeId = id
        w.attributes = lp
        true
    }.getOrDefault(false)
}

/**
 * 1.22 item 7b: where the held mode goes back. Restoring belongs to a navigation moment, never to the video closing:
 * a movie or show page and the movie player keep it; anything else (browse rows, Home, Live, Guide, Search,
 * Settings) restores it. Pure, so the rule is tested (DisplayHoldTest).
 */
object DisplayHold {
    enum class Place { TITLE_PAGE, VOD_PLAYER, LIVE_PLAYER, OTHER }

    fun keeps(place: Place) = place == Place.TITLE_PAGE || place == Place.VOD_PLAYER

    fun placeOf(s: Screen): Place = when (s) {
        is Screen.MovieDetail, is Screen.ShowDetail -> Place.TITLE_PAGE
        is Screen.VodPlayer -> Place.VOD_PLAYER
        is Screen.Player -> Place.LIVE_PLAYER
        else -> Place.OTHER
    }

    fun onScreen(a: Activity, s: Screen) {
        if (!keeps(placeOf(s)) && DisplayModeMatcher.forTitle) DisplayModeMatcher.restore(a, now = true, why = "left the title for " + name(s))
    }

    /** A short screen name for the problem log ("Browse Home", "Guide", "Movie page"). */
    fun name(s: Screen): String = when (s) {
        is Screen.Browse -> "Browse " + s.tab.label
        is Screen.Guide -> "Guide"
        is Screen.MovieDetail -> "Movie page"
        is Screen.ShowDetail -> "Show page"
        is Screen.VodPlayer -> "Movie player"
        is Screen.Player -> "Live player"
        else -> s::class.simpleName ?: "Screen"
    }
}

/**
 * 1.22 item 7a: the frame rate measured for a title, kept on this TV so the next play switches before it starts (no
 * measuring, no switch after the sound has begun). Keyed by episode or movie, with the series as a fallback (a show's
 * episodes nearly always share one rate). At most [max] titles, least recently used dropped. Pure; [RateMemoryStore]
 * keeps it in preferences.
 */
class RateMemory(val max: Int = MAX) {
    private val map = LinkedHashMap<String, Float>(16, 0.75f, true)

    fun get(title: String?, series: String?): Float? = hit(title, series)?.rate

    /** Review 1.22 A-S2: which entry answered: [own] is the title's (episode or movie) own, false is the series fallback. */
    data class Hit(val rate: Float, val own: Boolean)
    fun hit(title: String?, series: String?): Hit? = title?.let { map[it] }?.let { Hit(it, true) } ?: series?.let { map[it] }?.let { Hit(it, false) }

    /** Remembers [rate] for [key]; returns the keys dropped to stay inside [max]. */
    fun put(key: String, rate: Float): List<String> {
        if (key.length > MAX_KEY) return emptyList()
        map[key] = rate
        val gone = ArrayList<String>()
        while (map.size > max) { val k = map.keys.first(); map.remove(k); gone += k }
        return gone
    }

    fun size() = map.size
    fun entries(): List<Pair<String, Float>> = map.entries.map { it.key to it.value }

    companion object {
        const val MAX = 400
        const val MAX_KEY = 80
        fun titleKey(kind: Char, id: String) = "$kind:$id"
    }
}

object RateMemoryStore {
    @Volatile private var one: RateMemory? = null
    private fun p(ctx: Context) = ctx.getSharedPreferences("framerates", Context.MODE_PRIVATE)

    @Synchronized fun hitFor(ctx: Context, title: String?, series: String?) = of(ctx).hit(title, series)

    @Synchronized fun of(ctx: Context): RateMemory = one ?: RateMemory().also { m ->
        // Stored as "rate,order" so the least recently used order survives a restart.
        p(ctx).all.mapNotNull { (k, v) -> (v as? String)?.split(',')?.takeIf { it.size == 2 }?.let { s -> s[0].toFloatOrNull()?.let { r -> Triple(k, r, s[1].toLongOrNull() ?: 0L) } } }
            .sortedBy { it.third }.forEach { m.put(it.first, it.second) }
        one = m
    }

    /** Remembers a rate for the title and its series. Writes only when it changed. */
    @Synchronized fun remember(ctx: Context, keys: List<String>, rate: Float) {
        val m = of(ctx)
        val e = p(ctx).edit()
        var changed = false
        for (k in keys) {
            val known = m.get(k, null)
            m.put(k, rate).forEach { e.remove(it); changed = true }
            if (known == null || !FrameRates.same(known, rate)) { e.putString(k, "$rate,${System.currentTimeMillis()}"); changed = true }
        }
        if (changed) e.apply()
    }
}
