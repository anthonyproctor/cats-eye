package me.proctor.shieldplayer.cloud

import me.proctor.shieldplayer.sync.Record
import kotlin.math.abs

/**
 * 1.50: the time to stamp things with. It's the TV's own clock, unless an answer that can be trusted (Google's, or the
 * paired hub's signed one) showed it more than [SLACK_MS] off; then it's that answer's time plus the time passed since.
 * The slack is the hub's own (Merge.correctSkew): a TV that stamps by this is never corrected by its hub, so its items have
 * one time everywhere. The two are compared at every question, so a clock put right, or wrong, halfway is noticed. In
 * memory only: taught by nobody (Google Drive off), it's the TV's own clock exactly.
 *
 * Until there has been an answer, what this TV writes is held back ([hold]) and its time put right afterwards ([settle]).
 * [floor]: a day this app can't have run before; a time earlier than that is wrong whoever wrote it.
 */
class TrustedClock(
    private val wall: () -> Long,
    private val elapsed: () -> Long,
    private val floor: Long,
    bootNow: Lazy<Long>,
) {
    /** [boot]: which start of the TV this is (Settings.Global.BOOT_COUNT): [elapsed] begins again with each. The app gives it lazily: it's asked for only once something is held, so never with Google Drive off. */
    constructor(wall: () -> Long, elapsed: () -> Long, floor: Long = FLOOR, boot: Long = 0) : this(wall, elapsed, floor, lazyOf(boot))
    private val boot by bootNow
    enum class From { GOOGLE, HUB }
    private class Known(val time: Long, val at: Long)
    /** [wall] and [at]: both clocks when it was written, or [at] alone when that wasn't seen. [boot]: which start [at] counts from. */
    private class Held(val ts: Long, val wall: Long?, val at: Long, val boot: Long)

    private val born = elapsed()
    private var google: Known? = null
    private var hub: Known? = null
    private val held = LinkedHashMap<String, Held>()

    /** The hub wins when both have answered. */
    private fun trusted(at: Long = elapsed()): Long? = (hub ?: google)?.let { it.time + (at - it.at) }

    @Synchronized fun now(): Long { val w = wall(); val t = trusted() ?: return w; return if (abs(w - t) > SLACK_MS) t else w }

    /** Now, once a trusted answer has come; null before that. */
    @Synchronized fun sure(): Long? = trusted()?.let { now() }

    /** An answer said it was [time]. [took]: how long the question and answer took; a slow one says little, and doesn't replace a better one. */
    @Synchronized fun learn(time: Long, from: From, took: Long = 0) {
        if (time < floor) return // an answer from before this app existed can't be right either
        if (took > SLACK_MS && (if (from == From.HUB) hub else google) != null) return
        val k = Known(time, elapsed() - took / 2)
        if (from == From.HUB) hub = k else google = k
    }

    /**
     * This TV's own [r] was written, just now when [local]. True when its time can't be relied on yet: it isn't to be sent,
     * nor remembered anywhere, before [settle] has given it back. A copy of it from elsewhere (the hub's, with the time put
     * right) ends the waiting.
     */
    @Synchronized fun hold(r: Record, local: Boolean): Boolean {
        val impossible = r.ts < floor && r.ts != me.proctor.shieldplayer.sync.Teams.LONG_AGO
        if (held[r.key]?.ts == r.ts) return true // still the same one (no two writes of an item have one time), still waiting
        if (!impossible && !(local && trusted() == null)) {
            // Written a moment before the time became known, or after an item that was still waiting: stamped by the wrong clock.
            val t = trusted(); val w = wall()
            val ahead = local && t != null && r.ts > t + SLACK_MS
            if (ahead || (local && t != null && abs(w - t) > SLACK_MS && abs(r.ts - w) <= SLACK_MS)) { held[r.key] = Held(r.ts, if (ahead) r.ts else w, elapsed(), boot); return true }
            held.remove(r.key); return false
        }
        held[r.key] = if (local) Held(r.ts, wall(), elapsed(), boot) else Held(r.ts, null, born, boot)
        return true
    }
    @Synchronized fun isHeld(key: String) = key in held
    val holding: Boolean @Synchronized get() = held.isNotEmpty()
    /** Items are waiting, and the time is known now. */
    val due: Boolean @Synchronized get() = held.isNotEmpty() && trusted() != null

    /**
     * Each held record as it is and as it should be, moved by as much as the clock was off when it was written. [get] reads
     * the store, and is never called with this clock's lock held: a press holds the store's while it asks for this one.
     * Each stays held until [done], so nobody takes the wrong time for a right one in between.
     */
    fun settle(get: (String) -> Record?): List<Pair<Record, Record>> {
        val all = synchronized(this) { if (trusted() == null) return emptyList(); held.toMap() }
        return all.mapNotNull { (k, h) ->
            val r = get(k)
            if (r?.ts == h.ts) r to right(r, h) else { synchronized(this) { if (held[k] === h) held.remove(k) }; null } // replaced by the hub's or a file's
        }
    }

    /** The store has [r] with the right time now. */
    @Synchronized fun done(r: Record) { held.remove(r.key) }

    @Synchronized private fun right(r: Record, h: Held): Record {
        val now = trusted()!!
        val by = when {
            // The TV was started again since: all there is to go by is how far off its clock is now.
            h.boot != boot -> now - wall()
            h.wall == null -> trusted(h.at)!! - r.ts
            else -> trusted(h.at)!! - h.wall
        }
        return if (abs(by) <= SLACK_MS && r.ts >= floor) r else r.copy(ts = minOf(r.ts + by, now))
    }

    /** Google Drive turned off on this TV: the TV's own clock again, exactly. */
    @Synchronized fun reset() { google = null; hub = null; held.clear() }

    /** How far the hub's clock is from Google's, once both are known. Far apart, "later" means different things at home and away. */
    val hubOff: Long? @Synchronized get() { val h = hub ?: return null; val g = google ?: return null; return (h.time - h.at) - (g.time - g.at) }

    /** What's held, to be kept over a restart: the app can close before anybody has said the time. */
    @Synchronized fun save(): Map<String, List<Long>> = held.mapValues { (_, h) -> listOf(h.ts, h.wall ?: -1, h.at, h.boot) }
    @Synchronized fun restore(m: Map<String, List<Long>>) { for ((k, v) in m) if (k !in held && v.size == 4) held[k] = Held(v[0], v[1].takeIf { it >= 0 }, v[2], v[3]) }

    companion object {
        /** The most a hub leaves alone. */
        const val SLACK_MS = 2_000L
        /**
         * 1 November 2026: nobody had this app before the 28th. 1.51: it was the day this file was written, a month later, and
         * everything a household had from before that would have counted as made this minute, and won over what came after it.
         */
        const val FLOOR = 1_793_491_200_000L
    }
}
