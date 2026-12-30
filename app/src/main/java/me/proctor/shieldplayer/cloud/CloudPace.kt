package me.proctor.shieldplayer.cloud

/**
 * 1.51: when Google Drive is asked (build spec, section 7). It only decides; [CloudSync] does it. The app says what's going on
 * here whether Drive is on or not (a few fields are set, nothing else happens), so turning it on finds the picture ready.
 * Times are [elapsed]'s, which no clock change moves.
 *
 * Nothing before Home is drawn, nothing in the background, nothing after 30 idle minutes.
 */
class CloudPace(private val elapsed: () -> Long, private val random: () -> Double = Math::random) {
    enum class Do { CHECK, SEND }
    /** [what] now, or (null) look again in [waitMs] at the latest; [NEVER] until something happens. */
    class Next(val what: Do?, val waitMs: Long)

    /** Told after anything here changed. Set while Drive is on. */
    @Volatile var wake: (() -> Unit)? = null

    private var drawnAt = -1L
    private var front = true
    private var playing = false
    private var playedAt = 0L
    private var pausedAt = -1L
    private var active = elapsed()
    private var checkedAt = -1L
    private var sentAt = -1L
    private var changedAt = -1L
    private var changedFirst = -1L
    private var fails = 0
    private var notBefore = 0L
    private var noWritesBefore = 0L
    private var checkBy = NEVER
    private var asked = false
    /** Somebody has just turned it on and is waiting for the first check: it doesn't wait for Home (in the set-up guide there isn't one yet). */
    private var waited = false

    private fun say(f: (Long) -> Unit) { synchronized(this) { f(elapsed()) }; wake?.invoke() }

    // ---------------------------------------------------------------- what the app says

    /** Home is on screen, drawn. The first check comes [FIRST_MS] later. */
    fun homeDrawn() = say { if (drawnAt < 0) drawnAt = it }
    /** Somebody is using the TV. */
    fun touched() = say { active = it }
    /** On screen again (the TV woke), or gone from it. */
    fun front(on: Boolean) { if (synchronized(this) { front } != on) say { front = on; if (on) { active = it; look(it) } } }
    /** Somebody was picked. */
    fun person() = say { active = it; look(it) }
    private fun look(now: Long) { if (checkedAt < 0 || now - checkedAt > AGAIN_MS) checkBy = minOf(checkBy, now) }
    /** A player is on screen. */
    fun player(on: Boolean) = say { if (on != playing) { playing = on; pausedAt = -1; if (on) playedAt = it }; active = it }
    /** It stands still (paused, or loading), or runs. */
    fun paused(on: Boolean) = say { pausedAt = if (!on) -1 else if (pausedAt < 0) it else pausedAt }
    /** "Sync now". */
    fun now() = say { asked = true; active = it }
    /** [now], for whoever just turned it on: also before Home is drawn. */
    fun first() = say { asked = true; waited = true; active = it }
    val isPlaying: Boolean @Synchronized get() = playing

    // ---------------------------------------------------------------- what the engine says

    /** Something here waits to be sent. */
    fun changed() = say { changedAt = it; if (changedFirst < 0) changedFirst = it }
    /** The other TVs have more for this one than its hub takes at once. */
    fun more() = say { checkBy = minOf(checkBy, it + QUIET_MS) }

    /** A check or a send went well. [left]: something still waits. [saved]: writing worked, or there was nothing to write. */
    @Synchronized fun done(what: Do, left: Boolean, saved: Boolean = true) {
        val now = elapsed(); fails = 0; notBefore = 0; asked = false; waited = false; sentAt = now
        if (saved) noWritesBefore = 0
        if (what == Do.CHECK) { checkedAt = now; checkBy = NEVER }
        if (left) { changedAt = now; changedFirst = now } else { changedAt = -1; changedFirst = -1 }
    }
    /** It didn't. Waits 1, 2, 4, 8, then 10 minutes and a bit, or as long as Google asked for. Returns how many in a row. */
    @Synchronized fun failed(askedFor: Long = 0): Int {
        asked = false; waited = false; fails++
        val w = minOf(MAX_WAIT_MS, MINUTE_MS shl minOf(fails - 1, 4))
        notBefore = elapsed() + maxOf(w + (w * 0.2 * random()).toLong(), askedFor)
        return fails
    }
    /** A hub join came in between: again soon, and nobody's fault. */
    @Synchronized fun cutShort() { asked = false; waited = false; notBefore = elapsed() + QUIET_MS }
    /** Nothing can be saved there for now (Google's storage is full); reading goes on. */
    @Synchronized fun noWrites() { val now = elapsed(); noWritesBefore = now + HOUR_MS; checkedAt = now; checkBy = NEVER; asked = false; waited = false }
    /** A check that only read, until then. */
    @Synchronized fun mayWrite(): Boolean = asked || elapsed() >= noWritesBefore
    /** Turned on (again): nothing from before counts. */
    @Synchronized fun fresh() { checkedAt = -1; sentAt = -1; changedAt = -1; changedFirst = -1; fails = 0; notBefore = 0; noWritesBefore = 0; checkBy = NEVER; asked = false; waited = false }

    // ---------------------------------------------------------------- so

    @Synchronized fun next(): Next {
        val now = elapsed()
        if (!front) return Next(null, NEVER)
        if (asked && waited) return Next(Do.CHECK, 0)
        if (drawnAt < 0) return Next(null, NEVER)
        if (asked) return Next(Do.CHECK, 0)
        if (!playing && now - active >= IDLE_MS) return Next(null, NEVER)
        val check = if (playing) NEVER else if (checkedAt < 0) drawnAt + FIRST_MS else minOf(checkedAt + EVERY_MS, checkBy)
        val send = when {
            changedAt < 0 -> NEVER
            // A place in a movie is saved every minute: the small file goes now and then, and soon after a pause.
            playing -> minOf(maxOf(sentAt, playedAt) + PLAYING_MS, if (pausedAt >= 0) maxOf(pausedAt, changedAt) + QUIET_MS else NEVER)
            else -> minOf(changedAt + QUIET_MS, changedFirst + PLAYING_MS)
        }.let { if (it == NEVER) it else maxOf(it, noWritesBefore) }
        val at = maxOf(minOf(check, send), notBefore, drawnAt + FIRST_MS)
        if (minOf(check, send) == NEVER) return Next(null, NEVER)
        if (at > now) return Next(null, at - now)
        return Next(if (check <= now) Do.CHECK else Do.SEND, 0)
    }

    companion object {
        const val NEVER = Long.MAX_VALUE
        private const val MINUTE_MS = 60_000L
        private const val HOUR_MS = 60 * MINUTE_MS
        const val FIRST_MS = 5_000L
        const val QUIET_MS = 30_000L
        const val AGAIN_MS = 2 * MINUTE_MS
        const val EVERY_MS = 15 * MINUTE_MS
        const val PLAYING_MS = 10 * MINUTE_MS
        const val IDLE_MS = 30 * MINUTE_MS
        const val MAX_WAIT_MS = 10 * MINUTE_MS
    }
}
