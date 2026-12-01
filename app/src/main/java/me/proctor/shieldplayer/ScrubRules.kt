package me.proctor.shieldplayer

/**
 * 1.20 (Anthony on 1.19: "pausing and clicking around on a show seems clunky and glitchy, like I'm on episodes at the
 * bottom but it might be fast forwarding"): how Left and Right move the scrub thumb in the movie and episode player.
 * 1.19 stepped once per key event and grew the step by the count of events, so a key held for two seconds (about 30
 * repeats) jumped more than half an hour; and the seek fired 650 ms after the last event, which a busy moment could
 * hit while the key was still held. Now: a tap is 10 s; a hold moves at most every [REPEAT_MS], by 10 s for the first
 * 2 s held, 30 s up to 4 s and 60 s after; and the seek happens only once the key is let go (then [SEEK_AFTER_MS] of
 * quiet, so taps add up first). Pure, unit tested (VodKeysTest).
 */
object ScrubRules {
    const val REPEAT_MS = 150L
    const val SEEK_AFTER_MS = 650L
    /** Review 1.20 V1: with no Left/Right event for this long a "held" key counts as let go (its key-up was lost). */
    const val LOST_KEY_UP_MS = 1_000L
    /** Review 1.20 V3: one hold never moves the thumb more than this (a 6 s hold used to cover 22 minutes). */
    const val MAX_PER_HOLD_MS = 10 * 60_000L

    /** The step for a key event of a press that went down at [downTime], now at [eventTime]. */
    fun stepMs(downTime: Long, eventTime: Long): Long = when (eventTime - downTime) {
        in Long.MIN_VALUE until 2_000L -> 10_000L
        in 2_000L until 4_000L -> 30_000L
        else -> 60_000L
    }

    /** The step actually taken, given how far this hold has already moved ([movedThisHold], ms): capped per hold. */
    fun cappedStep(step: Long, movedThisHold: Long): Long = step.coerceAtMost((MAX_PER_HOLD_MS - movedThisHold).coerceAtLeast(0))

    /** Whether this key-down moves the thumb: the first event always, a repeat only [REPEAT_MS] after the last move. */
    fun accept(repeatCount: Int, eventTime: Long, lastMoveAt: Long): Boolean =
        repeatCount == 0 || eventTime - lastMoveAt >= REPEAT_MS
}

/**
 * 1.20: what a key does in the movie and episode player, by where focus is, so each key does one thing per state
 * (spec "1.20: VOD player key map"). Pure, unit tested (VodKeysTest). The player applies the answer.
 */
object VodKeys {
    /** Where focus is: the video, the episode row, the cast row (paused), or anything else (a menu, a card, the tray). */
    enum class Where { VIDEO, EPISODE_ROW, CAST_ROW, OTHER }
    enum class Action { NONE, PASS, PLAY_PAUSE, OPTIONS, RETRY, SKIP_INTRO, SCRUB_BACK, SCRUB_AHEAD, DOWN, SHOW_CONTROLS }

    /**
     * The OK key-up on the video ([press] from [OkHold]). A key-up whose key-down never reached the video (the OK that
     * picked an episode, a button or a menu item, handled before focus came back here) does nothing: in 1.19 it
     * paused or played.
     */
    fun okUp(press: OkHold.Press, error: Boolean, skipIntro: Boolean): Action = when (press) {
        OkHold.Press.NONE -> Action.NONE
        OkHold.Press.HOLD -> Action.OPTIONS
        OkHold.Press.SHORT -> when { error -> Action.RETRY; skipIntro -> Action.SKIP_INTRO; else -> Action.PLAY_PAUSE }
    }

    /**
     * Left and Right: on the video they scrub. In the episode row they move between its buttons; at either end they
     * stop there and never reach the video's scrub (1.19 seeked when Left went past Previous episode or Right past
     * Episodes, or when the row lost track of its focus).
     */
    fun leftRight(where: Where, right: Boolean): Action = when (where) {
        Where.VIDEO -> if (right) Action.SCRUB_AHEAD else Action.SCRUB_BACK
        Where.EPISODE_ROW -> Action.NONE // the player moves within the row by hand ([rowMove]); never a seek
        Where.CAST_ROW, Where.OTHER -> Action.PASS // their own focus moves; a key past their end does nothing here
    }

    /**
     * Review 1.20 V2: Left/Right in the episode row move between its [count] buttons by hand, never by the 2D focus
     * search (which, paused with the cast row under it, jumped down into the cast). At either end focus stays put.
     */
    fun rowMove(count: Int, current: Int, right: Boolean): Int =
        if (count <= 0) current else (current + if (right) 1 else -1).coerceIn(0, count - 1)
}
