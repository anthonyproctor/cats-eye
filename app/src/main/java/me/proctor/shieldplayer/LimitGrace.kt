package me.proctor.shieldplayer

/**
 * 1.34.2: a "stream limit" right after this TV's own stream was open or failed is most likely the provider still
 * counting that stream. The player then shows "Reconnecting…" and checks again after each wait in [waits] (80 s in
 * all) before it says "in use on another device". A fresh start with no recent stream shows the limit at once.
 * Playing again ([streamOpen]) resets the waits; a later drop gets a fresh set. Pure Kotlin, so it is unit tested.
 */
class LimitGrace(private val windowMs: Long = 90_000, private val waits: List<Long> = listOf(5_000L, 10_000L, 15_000L, 20_000L, 30_000L)) {
    private var lastOurs: Long? = null
    private var started: Long? = null
    private var attempt = 0

    /** A stream from this TV is playing (the player reached READY). */
    @Synchronized fun streamOpen(now: Long) { lastOurs = now; started = null; attempt = 0 }

    /**
     * How long to wait before checking the account again, or null to show [kind] now. [wasOpen]: this player's stream
     * was playing up to the failure. Every call also counts as this TV's stream failing at [now].
     */
    @Synchronized fun nextWait(kind: ErrorKind, now: Long, wasOpen: Boolean): Long? {
        if (kind != ErrorKind.STREAM_LIMIT) return null
        val recent = wasOpen || lastOurs?.let { now - it in 0..windowMs } == true
        lastOurs = now
        val s = started
        if (s == null || now - s > windowMs + waits.sum()) { started = now; attempt = 0 }
        if (!recent || attempt >= waits.size) return null
        return waits[attempt++]
    }

    companion object { val shared = LimitGrace() }
}
