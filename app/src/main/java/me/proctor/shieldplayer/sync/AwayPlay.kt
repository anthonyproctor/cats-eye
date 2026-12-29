package me.proctor.shieldplayer.sync

import me.proctor.shieldplayer.AccountCheck

/**
 * 1.50: playing when the home hub can't be reached (a Shield taken on a trip, or the hub's computer has died). Up to 1.49 a
 * login that came from the hub played nothing without it, so two TVs could never share one. Now the TV service itself
 * is asked whether the login is free: the same count the hub's leases are already checked against. [SyncManager] does it;
 * the rules and the words are here.
 *
 * Only ever the login saved on this TV. Never another one of the household's, and never after the hub said no.
 */
object AwayRules {
    enum class Says { FREE, IN_USE, /** It answered, with no count. */ NO_COUNT, /** It couldn't be asked. */ NO_ANSWER, BAD_LOGIN, INACTIVE }

    fun read(c: AccountCheck?): Says = when {
        c == null -> Says.NO_ANSWER
        !c.authOk -> Says.BAD_LOGIN
        !c.active -> Says.INACTIVE
        !c.counted -> Says.NO_COUNT
        c.activeConnections >= c.maxConnections -> Says.IN_USE
        else -> Says.FREE
    }

    /** While this TV plays on it, its own stream is in the count: more than the plan allows means somebody else is on too. */
    fun crowded(c: AccountCheck?): Boolean = c != null && c.authOk && c.active && c.counted && c.activeConnections > c.maxConnections

    /** Tests make these short. */
    data class Times(
        /** Another channel or title this soon after this TV's own stream ended isn't asked about: the count would only show that stream. */
        val graceMs: Long = 15_000,
        /** How long the service may still count this TV's own last stream (as LimitGrace allows for). */
        val oursMs: Long = 90_000,
        /** Until then "in use" may be that stream, so it's looked at again this often before it's said. */
        val settleStepMs: Long = 4_000,
        /** How long a play that found no hub, after every retry, stands for the next one. */
        val hubLostMs: Long = 120_000,
        /** A "not now" stands this long, so a run of presses under the card asks once. */
        val noStandsMs: Long = 5_000,
        /** Two TVs may have started in the same second, so the count is looked at once more, at a different moment on each. */
        val lookAfterMs: LongRange = 10_000L..25_000L,
        /** Over the limit then: [LOOKS] looks in a row before this TV stops. */
        val lookAgainMs: LongRange = 20_000L..40_000L,
        /** A stream that lost its lease: the hub gives the login out 50 s after its last answer, so the look comes this long after the search for it. */
        val lookLeasedMs: LongRange = 15_000L..25_000L,
        /** Two TVs' turns to stop are [oursMs] and this apart, and a turn is this long ([Looks]). */
        val turnGapMs: Long = 45_000, val turnMs: Long = 15_000,
        val hubRetryMs: Long = 30_000, val tickMs: Long = 1_000,
    )
    const val LOOKS = 3
    /** How many turns there are; a TV's comes from its device id. Two TVs with the same one could both stop (1 in 8). */
    const val TURNS = 8
    const val LOOK_MAX_MS = 10 * 60_000L
}

/**
 * 1.50: when a stream that plays without the hub asks the service for its count, and whether it's the one that has to stop.
 * Pure: time, chance and the answers are given ([SyncManager.watchAway] runs it).
 *  - A connection of this TV's own that closed in the last [AwayRules.Times.oursMs] may still be counted, so nothing is asked
 *    until it can't be, and the looks start over. A TV on its own never takes itself for somebody else.
 *  - Two TVs that started in the same second both see two streams. The one that stops is still counted for a while, so they
 *    can't decide close together: each stops only in its own turn, by the clock and its device id.
 *  - No turn is waited for when the other one isn't looking: it holds the hub's lease ([leased], [heldByAnother]).
 *  - No answer isn't an answer: asked again, less and less often.
 */
class Looks(private val t: AwayRules.Times, deviceId: String, private val leased: Boolean, now: Long, private val rnd: kotlin.random.Random = kotlin.random.Random.Default) {
    private val turn = deviceId.hashCode().mod(AwayRules.TURNS)
    private val turnEvery = t.oursMs + t.turnGapMs
    private var at = now + (if (leased) t.lookLeasedMs else t.lookAfterMs).random(rnd)
    private var crowded = 0
    private var unanswered = 0
    private var held = false
    private var quietHeld = 0
    /** It was looked at, and this TV is alone on the login. */
    var done = false; private set

    private fun myTurn(now: Long) = (now - turn * turnEvery).mod(turnEvery * AwayRules.TURNS) < t.turnMs
    private fun nextTurn(now: Long): Long { val round = turnEvery * AwayRules.TURNS; return now + round - (now - turn * turnEvery).mod(round) }
    private val waitsForTurn get() = !leased && !held

    /** Ask the service now? [closed]: when a connection of this TV's own on this login last closed (0: none). */
    fun due(now: Long, closed: Long): Boolean {
        if (done || now < at) return false
        if (now - closed in 0 until t.oursMs) { crowded = 0; at = closed + t.oursMs; return false }
        return true
    }

    /** The service's answer to a look at [now]. True: somebody else is on this login too, and this TV is the one that stops. */
    fun answer(now: Long, closed: Long, c: AccountCheck?): Boolean {
        if (closed > now) { crowded = 0; at = closed + t.oursMs; return false } // changed while it was asked
        if (c == null) { at = now + minOf(t.lookAgainMs.random(rnd) shl minOf(unanswered++, 10), AwayRules.LOOK_MAX_MS); return false }
        unanswered = 0
        if (!AwayRules.crowded(c)) { done = true; if (held) quietHeld++; return false }
        crowded++; quietHeld = 0
        if (crowded >= AwayRules.LOOKS && (!waitsForTurn || myTurn(now))) return true
        at = if (waitsForTurn && crowded >= AwayRules.LOOKS - 1) nextTurn(now) else now + t.lookAgainMs.random(rnd)
        return false
    }

    /** The hub says another TV has this login now. One quiet look isn't the last word then. */
    fun heldByAnother(now: Long) {
        held = true
        if (done) { done = false; crowded = 0; at = now }
        else if (crowded > 0) at = minOf(at, now + t.lookAgainMs.random(rnd))
    }

    /** How long until the hub is asked about that login again (and the service with it): after a few quiet looks, less and less often. */
    fun heldWaitMs(): Long = minOf(t.hubRetryMs shl (quietHeld - AwayRules.LOOKS + 1).coerceIn(0, 10), AwayRules.LOOK_MAX_MS)
}

/**
 * 1.50: "Play anyway" is a person's word about tonight, so it doesn't last for good: until the hub answers ([end]), [LAST_MS] after
 * the last stream without the hub, or the TV being left alone for [ALONE_MS] with nothing playing (it slept).
 */
class AnywayYes {
    private var used = 0L
    @Synchronized fun say(now: Long) { used = now }
    @Synchronized fun end() { used = 0 }
    /** A stream without the hub ended. */
    @Synchronized fun streamed(now: Long) { if (used != 0L) used = now }
    @Synchronized fun stands(now: Long, playing: Boolean): Boolean {
        if (used != 0L && !playing && now - used !in 0 until LAST_MS) used = 0
        return used != 0L
    }
    /** The remote again, after [alone] ms without it. */
    @Synchronized fun touched(now: Long, alone: Long, playing: Boolean) { if (used != 0L && !playing && alone >= ALONE_MS && now - used >= ALONE_MS) used = 0 }

    companion object { const val LAST_MS = 4 * 3_600_000L; const val ALONE_MS = 3_600_000L }
}

object AwayWords {
    /** Said once, as the picture starts; not again until the hub has been back. */
    const val NOTE = HubWords.DOWN + ". Playing with the login saved on this TV."
    const val ANYWAY = "Play anyway"
    /** While "in use" may still be this TV's own last stream. */
    const val CHECKING = "Checking your login\u2026"

    val IN_USE = SyncManager.Access.Busy("This login is being watched somewhere else",
        "Your home hub can't be reached, so there's no other login to use. Stop the other stream, then try again. If this TV was just playing, give it a minute.")
    /** The service gives no count. Only the person knows whether anybody else is watching, so they're asked. */
    val NO_COUNT = SyncManager.Access.Busy("Is another TV watching?",
        "Your home hub can't be reached, and your TV service doesn't say if this login is in use. If another TV is on it, playing here can stop it.", ANYWAY)
    val NO_ANSWER = SyncManager.Access.Busy(HubWords.DOWN + " or your TV service", "Check this TV's internet connection, then try again.")
    val BAD_LOGIN = SyncManager.Access.Busy("Your TV service didn't accept this TV's login", "Your home hub can't be reached for a newer one. Try again when it's back.")
    val INACTIVE = SyncManager.Access.Busy("Your account isn't active", "Your TV service says so. Renew it or contact them, then try again.")
    /** What to say instead of playing; null when the login is free. */
    fun no(says: AwayRules.Says): SyncManager.Access.Busy? = when (says) {
        AwayRules.Says.FREE -> null
        AwayRules.Says.IN_USE -> IN_USE
        AwayRules.Says.NO_COUNT -> NO_COUNT
        AwayRules.Says.NO_ANSWER -> NO_ANSWER
        AwayRules.Says.BAD_LOGIN -> BAD_LOGIN
        AwayRules.Says.INACTIVE -> INACTIVE
    }

    /** The hub answered and said no: that stays no. */
    val NOT_PAIRED = SyncManager.Access.Busy("This TV isn't paired with your home hub any more", "Pair it again in Settings > Hub and sync.")
    val HUB_TROUBLE = SyncManager.Access.Busy("Your home hub couldn't give this TV a stream", "It answered, but something went wrong there. Wait a moment, then try again.")
}
