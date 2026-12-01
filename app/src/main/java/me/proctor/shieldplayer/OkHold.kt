package me.proctor.shieldplayer

/**
 * 1.19.1 (living room: "i cant hold ok and choose a diff feed"): Hold OK in the players. It used to count only a key-down
 * with repeatCount exactly 1, so a hold whose repeats didn't arrive as that one event (a remote that sends no repeats,
 * or the first repeat landing somewhere else) never opened Options. Now a hold is any of: a repeat (any count), the
 * system's long-press flag, or the key held [HOLD_MS] by the clock, measured from the key's own down time on the
 * key-up too. A key-up with no key-down seen here (the OK that opened the player) is ignored. Pure, unit tested.
 */
class OkHold(private val holdMs: Long = HOLD_MS) {
    private var downAt = -1L
    private var held = false

    /** A key-down of OK. True the first time this press counts as a hold (to act at once, if the caller wants). */
    fun down(downTime: Long, eventTime: Long, repeatCount: Int, longPressFlag: Boolean): Boolean {
        if (repeatCount == 0 || downAt != downTime) { downAt = downTime; held = false }
        if (!held && (repeatCount >= 1 || longPressFlag || eventTime - downTime >= holdMs)) { held = true; return true }
        return false
    }

    enum class Press { NONE, SHORT, HOLD }

    /** The key-up: what the press was. NONE when its key-down never reached here. */
    fun up(downTime: Long, eventTime: Long): Press {
        val seen = downAt == downTime
        val r = when {
            !seen -> Press.NONE
            held || eventTime - downTime >= holdMs -> Press.HOLD
            else -> Press.SHORT
        }
        downAt = -1L; held = false
        return r
    }

    companion object { const val HOLD_MS = 450L }
}
