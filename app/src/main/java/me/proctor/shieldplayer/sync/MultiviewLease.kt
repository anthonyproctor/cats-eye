package me.proctor.shieldplayer.sync

import me.proctor.shieldplayer.AccountCheck
import me.proctor.shieldplayer.Credentials
import me.proctor.shieldplayer.StreamSlot
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.io.IOException

/*
 * 1.35 multiview, Part 1 (no screen yet): the second game's lease, the lease ids a crash would leave behind, and the
 * two-tile lease session the 1.36 screens drive. Design: ideas desk multiview-design-2026-12-13.md, section 1, and the
 * adopted second opinion (1: a real hub lease only; 2: settle after a handover; 3: probe the decoder first, never
 * auto-retry; 5: the tile role on the heartbeat; 6: device_limit; 7: persisted ids; 8: cancel on ON_STOP).
 */

/**
 * The hub lease ids this TV holds, kept in app-private storage (1.35, second opinion 7). Written on every grant,
 * re-take and claim, and cleared on release, so after a crash or a force stop the next start releases them before it
 * asks for anything: reopening within the hub's 45 s doesn't find both logins still "in use" by this TV. Never logged
 * (an id only works with this device's signing key anyway). Bounded at [cap] ids.
 */
class LeaseLedger(private val store: Store, private val cap: Int = 8) {
    interface Store { fun read(): List<String>; fun write(ids: List<String>) }

    private val lock = Any()
    private var drained = false

    fun add(id: String) = synchronized(lock) {
        val l = store.read()
        if (id !in l) store.write((l + id).takeLast(cap))
    }

    /** A lease re-taken under a new id (the hub restarted): the old id is gone, the new one is kept. */
    fun replace(old: String, new: String) = synchronized(lock) {
        store.write((store.read().filter { it != old && it != new } + new).takeLast(cap))
    }

    fun remove(id: String) = synchronized(lock) {
        val l = store.read()
        if (id in l) store.write(l - id)
    }

    fun ids(): List<String> = synchronized(lock) { store.read() }

    /**
     * Once per process, before this TV's first lease: releases every id the last run left behind through [release]
     * (synchronously; an id the hub no longer knows is answered "ok" and costs nothing), then forgets them. A lease
     * asked for while this runs waits for it. Returns how many were released (0 after the first call).
     */
    fun drainOnce(release: (String) -> Unit): Int = synchronized(lock) {
        if (drained) return 0
        drained = true
        val l = store.read()
        l.forEach { runCatching { release(it) } }
        if (l.isNotEmpty()) store.write(emptyList())
        l.size
    }

    /** App-private SharedPreferences, written with commit() so the id is on flash before the stream opens. */
    class Prefs(private val sp: android.content.SharedPreferences) : Store {
        override fun read(): List<String> = sp.getString(KEY, null)?.split(',')?.filter { it.isNotBlank() }.orEmpty()
        override fun write(ids: List<String>) { sp.edit().putString(KEY, ids.joinToString(",")).commit() }
        private companion object { const val KEY = "live_leases" }
    }
}

/** The second game's lease: a real hub lease, or no second game. Pure (the hub, the provider check and time are given). */
object Multiview {
    const val PURPOSE = "multiview"
    const val LIVE = "live"

    /** Why tile B can't start before any hub answer counts (second opinion 1 and 3). */
    enum class Refusal { NO_HUB, HUB_DOWN, NO_LOGINS, NO_TILE_A_LEASE, SAME_LOGIN, DECODER }

    sealed interface Result {
        data class Ok(val creds: Credentials, val leaseId: String, val loginId: String, val loginKey: String, val label: String?,
                      val ttlMs: Long, val beatMs: Long, val sentAt: Long) : Result
        /** The other login is in use (another TV, a priority TV, or outside Cats Eye). Tile B never opens. */
        data class Busy(val message: String) : Result
        /** The hub's 2-lease cap. Can't happen with two tiles; logged as a bug, and they stay on one game. */
        data object DeviceLimit : Result
        data class Refused(val why: Refusal) : Result
        /** Back, or the app left the screen, while it waited: anything it held is released. */
        data object Cancelled : Result
    }

    /** What tile A plays on: its hub lease (null: not a hub lease), that lease's login id, and the login's key. */
    data class TileA(val leaseId: String?, val loginId: String?, val loginKey: String?)

    /** The hub calls tile B makes. [SyncClient] in the app, a fake in tests. */
    interface Api {
        fun lease(purpose: String, exclude: List<String>, host: String?): SyncClient.LeaseResult
        fun claim(leaseId: String, onWait: (Int) -> Unit): SyncClient.LeaseResult?
        fun release(leaseId: String)
    }

    class ClientApi(private val c: SyncClient) : Api {
        override fun lease(purpose: String, exclude: List<String>, host: String?) = c.lease(purpose, exclude, host = host)
        override fun claim(leaseId: String, onWait: (Int) -> Unit) = c.claim(leaseId, onWait)
        override fun release(leaseId: String) = c.release(leaseId)
    }

    const val DEVICE_LIMIT_MESSAGE = "This TV already has two streams open. Close one and try again."

    fun message(r: Result): String? = when (r) {
        is Result.Ok, Result.Cancelled -> null
        is Result.Busy -> r.message
        Result.DeviceLimit -> DEVICE_LIMIT_MESSAGE
        is Result.Refused -> when (r.why) {
            Refusal.NO_HUB -> "Two games at once needs a Cats Eye hub with two logins."
            Refusal.HUB_DOWN -> "Can't reach your home hub, so a second game can't start."
            Refusal.NO_LOGINS -> "Your hub has no second login for this provider."
            Refusal.NO_TILE_A_LEASE -> "This game isn't on one of your hub's logins, so a second game can't start."
            Refusal.SAME_LOGIN -> "Your hub has no second login free."
            Refusal.DECODER -> "This TV couldn't start a second video decoder, so it stays on one game."
        }
    }

    /** "The other login is in use on Garage Shield." This TV's own name (tile A's holder) is left out. */
    fun busyMessage(holders: List<String>, self: String?): String {
        val names = holders.filter { it != self && it.isNotBlank() }.distinct()
        return if (names.isEmpty()) "The other login is in use." else "The other login is in use on ${names.joinToString(" and ")}."
    }

    /**
     * Tile B's lease. Blocking; run it off the main thread. In order, nothing later runs when an earlier step says no:
     *  1. a hub client (mode CLIENT, reachable) and tile A on a hub lease: never this TV's own or saved logins, so never
     *     a login outside the hub's pool (someone else's login on this TV is not in it);
     *  2. [probe]: a second hardware decoder starts here, so the other TV is never bumped for nothing;
     *  3. one `multiview` lease, excluding tile A's login. A priority TV may get `202 pending`: it claims every
     *     retry_ms, telling [onWait] the hub's wait_s, until the hub hands over, the TTL + 15 s give-up, or [alive]
     *     turns false (Back, ON_STOP); a lease it gives up is released;
     *  4. the provider check, rechecked for the hub's settle_ms after a handover (the bumped TV's connection may
     *     still be counted for a moment). Still busy: released, Busy. Tile B never retries on its own.
     * [onLease] hears every lease id it gets (persist it), [onReleased] every id it gives back.
     */
    fun acquire(
        clientMode: Boolean, api: Api?, tileA: TileA?, host: String?, self: String?,
        probe: () -> Boolean, check: (PoolLogin) -> AccountCheck?, alive: () -> Boolean, onWait: (Int) -> Unit,
        onLease: (String) -> Unit, onReleased: (String) -> Unit,
        sleep: (Long) -> Unit = { Thread.sleep(it) }, now: () -> Long = System::currentTimeMillis,
    ): Result {
        if (!clientMode) return Result.Refused(Refusal.NO_HUB)
        if (tileA?.leaseId == null || tileA.loginId == null) return Result.Refused(Refusal.NO_TILE_A_LEASE)
        if (api == null) return Result.Refused(Refusal.HUB_DOWN)
        if (!alive()) return Result.Cancelled
        if (!runCatching(probe).getOrDefault(false)) return Result.Refused(Refusal.DECODER)
        if (!alive()) return Result.Cancelled
        var sentAt = now()
        // Review S2: any failure (unreachable, a refusal, a moved or untrusted hub, a bad answer) is "hub down", never a crash.
        var r = try { api.lease(PURPOSE, listOf(tileA.loginId), host) } catch (e: Exception) { return Result.Refused(Refusal.HUB_DOWN) }
        if (r is SyncClient.LeaseResult.Pending) {
            val p = r
            onLease(p.leaseId)
            val until = now() + LeasePolicy.handoverGiveUpMs(p.ttlMs)
            var got: SyncClient.LeaseResult? = null
            while (got == null && alive() && now() < until) {
                sleep(p.retryMs)
                if (!alive()) break
                sentAt = now()
                got = try { api.claim(p.leaseId, onWait) } catch (e: IOException) { null } catch (e: Exception) {
                    // Review S2: not a passing network blip (a refusal, a moved hub): give the pending lease back and stop.
                    runCatching { api.release(p.leaseId) }; onReleased(p.leaseId)
                    return Result.Refused(Refusal.HUB_DOWN)
                }
            }
            if (got == null) {
                runCatching { api.release(p.leaseId) }; onReleased(p.leaseId)
                return if (!alive()) Result.Cancelled else Result.Busy(busyMessage(emptyList(), self))
            }
            if (got !is SyncClient.LeaseResult.Got) { onReleased(p.leaseId) } // the hub dropped it: nothing to give back
            r = got
        }
        return when (r) {
            SyncClient.LeaseResult.NoLogins -> Result.Refused(Refusal.NO_LOGINS)
            SyncClient.LeaseResult.DeviceLimit -> Result.DeviceLimit
            is SyncClient.LeaseResult.Busy -> Result.Busy(busyMessage(r.holders, self))
            is SyncClient.LeaseResult.Pending -> Result.Busy(busyMessage(emptyList(), self))
            is SyncClient.LeaseResult.Got -> {
                onLease(r.leaseId)
                val login = r.login
                val key = HubLogins.key(login.server, login.username)
                fun giveBack(res: Result): Result { runCatching { api.release(r.leaseId) }; onReleased(r.leaseId); return res }
                if (login.id == tileA.loginId || (tileA.loginKey != null && key == tileA.loginKey)) return giveBack(Result.Refused(Refusal.SAME_LOGIN))
                if (!alive()) return giveBack(Result.Cancelled)
                val safeCheck = { runCatching { check(login) }.getOrNull() }
                val first = safeCheck()
                // Review N2: the settle recheck stops the moment Back or Home cancels, so the login goes back at once.
                val c = if (r.settleMs > 0) LeasePolicy.settle(r.settleMs, first, safeCheck, sleep, alive = alive) else first
                if (!alive()) return giveBack(Result.Cancelled)
                if (LeasePolicy.busyOutside(c)) return giveBack(Result.Busy("The other login is busy outside Cats Eye."))
                Result.Ok(login.creds(), r.leaseId, login.id, key, login.label, r.ttlMs, r.beatMs, sentAt)
            }
        }
    }
}

/**
 * The two tiles' leases on one TV (1.35 plumbing; the 1.36 screens drive it, and so does the debug two-tile player).
 * Tile A is the lease the player already had; tile B is asked for with [openB]. Every way out gives back slots first,
 * then leases: Back to one game ([closeB]), leaving the player or the app leaving the screen ([onStop], which also
 * cancels tile B's ask while it waits), and a revoke or lost lease of either tile ([onGone]).
 */
class MultiviewSession(
    private val scope: CoroutineScope,
    private val acquireB: suspend (tileA: String?, onWait: (Int) -> Unit) -> Multiview.Result,
    private val release: (String?) -> Unit,
    private val bindSlot: (String?, StreamSlot?) -> Unit,
    private val setRole: (String, String) -> Unit,
) {
    class Tile(val leaseId: String?, val slot: StreamSlot)

    sealed interface BState {
        data object Idle : BState
        /** Waiting on the hub's handover; [waitS] is the longest it can still take (null until the hub says). */
        data class Waiting(val waitS: Int?) : BState
        data class Playing(val creds: Credentials) : BState
        data class Failed(val result: Multiview.Result, val message: String?) : BState
    }

    /** What a lost or revoked lease did to the session. [last]: no tile is left (the full Stream moved card). */
    data class Collapse(val tile: Char, val last: Boolean)

    @Volatile var a: Tile? = null; private set
    @Volatile var b: Tile? = null; private set
    @Volatile var bState: BState = BState.Idle; private set
    private var job: Job? = null

    fun adoptA(leaseId: String?, slot: StreamSlot) { a = Tile(leaseId, slot) }

    /** Asks for tile B once (never retried on its own). [onState] hears Waiting, then Playing or Failed. */
    fun openB(onState: (BState) -> Unit) {
        if (job?.isActive == true || b != null) return
        val tileA = a?.leaseId
        fun set(s: BState) { bState = s; onState(s) }
        job = scope.launch {
            set(BState.Waiting(null))
            val r = try { acquireB(tileA) { w -> set(BState.Waiting(w)) } }
                catch (e: kotlinx.coroutines.CancellationException) { throw e }
                catch (e: Exception) { Multiview.Result.Refused(Multiview.Refusal.HUB_DOWN) } // review S2: never a crash
            if (r is Multiview.Result.Ok) {
                val slot = StreamSlot("tile-b")
                b = Tile(r.leaseId, slot)
                bindSlot(r.leaseId, slot)
                setRole(r.leaseId, Multiview.PURPOSE)
                set(BState.Playing(r.creds))
            } else {
                if (r == Multiview.Result.DeviceLimit) me.proctor.shieldplayer.ErrorLog.add("multiview", "device_limit")
                set(BState.Failed(r, Multiview.message(r)))
            }
        }
    }

    /** Back to one game, keeping tile A: tile B's slot is released (its player stops), then its lease. */
    fun closeB() {
        job?.cancel(); job = null
        b?.let { t -> b = null; t.slot.release(); bindSlot(t.leaseId, null); release(t.leaseId) }
        bState = BState.Idle
    }

    /** Leaving the player, Home or the TV sleeping (ON_STOP): tile B's ask is cancelled, both tiles let go. */
    fun onStop() {
        closeB()
        a?.let { t -> a = null; t.slot.release(); bindSlot(t.leaseId, null); release(t.leaseId) }
    }

    /**
     * A tile's lease was revoked or lost ([handle]; SyncManager already released its slot). Tile B going leaves tile A;
     * tile A going makes tile B the one game (its heartbeat says "live" from now on). Null: not one of these tiles.
     */
    fun onGone(handle: String): Collapse? {
        val ta = a; val tb = b
        return when {
            tb != null && tb.leaseId == handle -> { b = null; tb.slot.release(); bState = BState.Idle; Collapse('B', last = ta == null) }
            ta != null && ta.leaseId == handle -> {
                ta.slot.release()
                if (tb != null) { a = tb; b = null; bState = BState.Idle; tb.leaseId?.let { setRole(it, Multiview.LIVE) }; Collapse('A', last = false) }
                else {
                    // Review N1: tile A went while tile B was still being asked for: stop asking (its pending lease is
                    // released by the cancelled ask), so a second game never starts with no first one.
                    job?.cancel(); job = null; bState = BState.Idle
                    a = null; Collapse('A', last = true)
                }
            }
            else -> null
        }
    }
}
