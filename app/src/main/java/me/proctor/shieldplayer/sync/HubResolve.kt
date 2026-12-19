package me.proctor.shieldplayer.sync

import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import java.net.Inet4Address
import java.net.InetAddress
import java.util.concurrent.Executor
import java.util.concurrent.ExecutorService
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

/**
 * 1.39.2 (living room Shield, 12/19 10:42): turning mDNS answers into hub addresses.
 *
 * What went wrong on 1.39.1 (corrected after the 1.39.2 review, from AOSP android11-release NsdService and netd's
 * MDnsSdListener): discovery found two ads for the same hub, the hub's own ("raspberrypi", with hub_id) and avahi's
 * ("Cats Eye hub on homeserver", from the hub install's own catseye-hub.avahi.service, no hub_id). Both resolves were
 * started at once. Android 11 allows one resolve per app at a time, so the hub's own ad was refused
 * FAILURE_ALREADY_ACTIVE, and 1.39.1's onResolveFailed did nothing: never retried. The avahi ad did resolve (netd sends
 * one GET_ADDR_SUCCESS per address; NsdService takes the first and logs "no client mapping" for the second, which is
 * harmless), but it carries no hub_id and 1.39.1 dropped it because null == null matched "our own hub" on a client TV.
 * The list stayed empty and the play said "Can't reach your home hub". A later hub release should put hub_id in
 * catseye-hub.avahi.service so that ad sorts first too.
 *
 * Now: resolves run strictly one at a time ([ResolveQueue]); ALREADY_ACTIVE is retried after a short pause a few
 * times; a resolve that never answers is given up after [ResolveQueue.TIMEOUT_MS] so the next one runs (on API 30 the
 * system slot stays held until a callback, possibly for the life of the process: then only known addresses help); an
 * answer with no address but a host name is looked up ([HostLookup]); a service found again, and every service when
 * recovery asks ([ResolveQueue.resolveAgain]), is resolved again, so a hub back at a new IP under the same name is
 * re-learned. The NSD calls sit behind [NsdPort], so JVM tests drive a fake one.
 */

/** One service discovery saw. [handle] is the system's own object (an NsdServiceInfo on a TV; anything in tests). */
data class NsdSeen(val name: String, val handle: Any? = null)

/** What a resolve gave: [address] an IP literal when the system had one, [hostName] the service's host when it said. */
data class NsdAnswer(val name: String, val address: String?, val hostName: String?, val port: Int, val attrs: Map<String, String> = emptyMap())

/** The system's resolve, in a form tests can fake. Exactly one of [resolve]'s callbacks runs, at most once; maybe never. */
interface NsdPort {
    fun resolve(s: NsdSeen, ok: (NsdAnswer) -> Unit, fail: (Int) -> Unit)
    /** Stop a resolve this queue gave up on (only the newer API can). */
    fun cancel(s: NsdSeen) {}
}

/**
 * Resolves found services one at a time. [deliver] gets each answer that carries (or was looked up to) an IP literal;
 * it runs on [io], never on the caller's thread. [schedule] runs a step later (retries, the give-up timer).
 */
class ResolveQueue(
    private val port: NsdPort,
    private val deliver: (NsdAnswer) -> Unit,
    private val lookup: (String) -> String? = { HostLookup.ip(it) },
    private val schedule: (Long, () -> Unit) -> Unit,
    /** Where host lookups block (review L4: never the scheduler's thread, so give-up timers aren't held up). */
    private val io: (() -> Unit) -> Unit,
    private val retryDelayMs: Long = RETRY_DELAY_MS,
    private val timeoutMs: Long = TIMEOUT_MS,
) {
    companion object {
        /** NsdManager.FAILURE_ALREADY_ACTIVE (the same value on every API level). */
        const val ALREADY_ACTIVE = 3
        const val MAX_RETRIES = 3
        const val RETRY_DELAY_MS = 300L
        /** A resolve that hasn't answered by now is given up (the 12/19 one never would), so the next one runs. */
        const val TIMEOUT_MS = 2_000L
        /** Services remembered at most (discovery's list is capped the same way). */
        const val MAX_SEEN = SyncManager.MAX_FOUND
    }

    private enum class State { QUEUED, ACTIVE, DONE, FAILED }
    private class Attempt(val seen: NsdSeen, val tries: Int, val token: Long)

    private val lock = Any()
    private val pending = ArrayDeque<NsdSeen>()
    private val seen = LinkedHashMap<String, NsdSeen>()
    private val state = HashMap<String, State>()
    private var active: Attempt? = null
    private var nextToken = 0L
    /** Resolves finished (answered, failed or given up); an answer counts once it has been delivered (re-check R3). */
    @Volatile var finished = 0
        private set
    /** Resolves that answered, counted after the answer was delivered (re-check R3: recovery waits on this). */
    @Volatile var succeeded = 0
        private set

    /** Discovery found [s]: queue it unless it's already queued or running (a resolved one is resolved again, M2). */
    fun found(s: NsdSeen) {
        synchronized(lock) {
            seen.remove(s.name); seen[s.name] = s
            while (seen.size > MAX_SEEN) { val k = seen.keys.first(); seen.remove(k); state.remove(k); pending.removeAll { it.name == k } }
            when (state[s.name]) {
                State.QUEUED -> { pending.replaceAll { if (it.name == s.name) s else it }; return }
                State.ACTIVE -> return
                // 1.39.2 review M2: found again (the hub may be back at a new IP under the same name): resolve again.
                else -> { state[s.name] = State.QUEUED; pending.addLast(s) }
            }
        }
        pump()
    }

    /** Discovery lost [name]: forget it (a running resolve finishes on its own). */
    fun lost(name: String) {
        synchronized(lock) {
            seen.remove(name); pending.removeAll { it.name == name }
            if (active?.seen?.name != name) state.remove(name)
        }
    }

    /** 1.39.2 item 3 and review M2: recovery resolves every service seen again (failed, given up, and resolved ones too,
     *  as 1.39.1 effectively did: an address may have changed), except one queued or running. True if any. */
    fun resolveAgain(): Boolean {
        var any = false
        synchronized(lock) {
            for ((name, s) in seen) if (state[name] != State.QUEUED && state[name] != State.ACTIVE) { state[name] = State.QUEUED; pending.addLast(s); any = true }
        }
        pump()
        return any
    }

    /** Nothing queued and nothing running. */
    fun idle(): Boolean = synchronized(lock) { active == null && pending.isEmpty() }

    /** Services discovery found that haven't resolved yet. */
    fun unresolved(): Int = synchronized(lock) { seen.keys.count { state[it] != State.DONE } }

    private fun pump() {
        val a = synchronized(lock) {
            if (active != null) return
            val s = pending.removeFirstOrNull() ?: return
            Attempt(s, 0, ++nextToken).also { active = it; state[s.name] = State.ACTIVE }
        }
        start(a)
    }

    private fun start(a: Attempt) {
        schedule(timeoutMs) { timedOut(a.token) }
        try {
            port.resolve(a.seen, { ans -> resolved(a.token, ans) }, { e -> failed(a.token, e) })
        } catch (e: Exception) {
            failed(a.token, -1)
        }
    }

    private fun resolved(token: Long, ans: NsdAnswer) {
        val wasActive = synchronized(lock) {
            val mine = active?.token == token
            if (mine) active = null
            // A late answer (after the give-up timer) still counts: the address is good. Re-check nit: a name that was
            // queued again meanwhile stays queued (marking it DONE would let a later found() queue a second copy).
            if ((seen.containsKey(ans.name) || state.containsKey(ans.name)) && state[ans.name] != State.QUEUED) state[ans.name] = State.DONE
            mine
        }
        // Re-check R3: counted only after the answer is delivered, so a waiter that sees the count also sees the answer.
        io {
            try { address(ans)?.let(deliver) } finally { synchronized(lock) { if (wasActive) finished++; succeeded++ } }
        }
        pump()
    }

    private fun failed(token: Long, code: Int) {
        val retry = synchronized(lock) {
            val a = active?.takeIf { it.token == token } ?: return
            if (code == ALREADY_ACTIVE && a.tries < MAX_RETRIES) {
                // Keep the slot: nothing else starts while another resolve is still active in the system.
                Attempt(a.seen, a.tries + 1, ++nextToken).also { active = it }
            } else {
                active = null; finished++
                if (state[a.seen.name] == State.ACTIVE) state[a.seen.name] = State.FAILED
                null
            }
        }
        if (retry != null) schedule(retryDelayMs * retry.tries) {
            if (synchronized(lock) { active === retry }) start(retry)
        } else pump()
    }

    private fun timedOut(token: Long) {
        val a = synchronized(lock) {
            val a = active?.takeIf { it.token == token } ?: return
            active = null; finished++
            if (state[a.seen.name] == State.ACTIVE) state[a.seen.name] = State.FAILED
            a
        }
        runCatching { port.cancel(a.seen) }
        pump()
    }

    /** The answer with an IP literal: its own, or its host name looked up. Null when there's neither. */
    private fun address(ans: NsdAnswer): NsdAnswer? {
        if (ans.port !in 1..65535) return null
        ans.address?.takeIf { HostLookup.isIpLiteral(it) }?.let { return ans.copy(address = it) }
        val h = (ans.hostName ?: ans.address)?.trim()?.trimEnd('.')?.takeIf { it.isNotEmpty() } ?: return null
        val ip = runCatching { lookup(h) }.getOrNull()?.takeIf { HostLookup.isIpLiteral(it) } ?: return null
        return ans.copy(address = ip)
    }
}

/** Host name to IP literal, bounded in time, never on the main thread (the caller is [ResolveQueue]'s io). */
object HostLookup {
    const val TIMEOUT_MS = 1_500L
    /** Review L4: where [ResolveQueue] runs answers that need a lookup (its own daemon threads, not the scheduler's). */
    val io: ExecutorService by lazy { java.util.concurrent.Executors.newCachedThreadPool { r -> Thread(r, "hub-lookup-io").apply { isDaemon = true } } }
    private val pool: ExecutorService by lazy { java.util.concurrent.Executors.newCachedThreadPool { r -> Thread(r, "hub-lookup").apply { isDaemon = true } } }

    fun isIpLiteral(s: String): Boolean {
        val h = s.trim().removePrefix("[").removeSuffix("]")
        return Regex("""\d{1,3}(\.\d{1,3}){3}""").matches(h) || (h.contains(':') && h.substringBefore('%').matches(Regex("[0-9a-fA-F:.]+")))
    }

    /** The first address for [host] (IPv4 first), or null within [timeoutMs]. */
    fun ip(host: String, timeoutMs: Long = TIMEOUT_MS): String? {
        if (!me.proctor.shieldplayer.preview.NetGate.allowed("hub-lookup")) return null
        val f = pool.submit<String?> {
            val all = InetAddress.getAllByName(host)
            (all.firstOrNull { it is Inet4Address } ?: all.firstOrNull())?.hostAddress
        }
        return try { f.get(timeoutMs, TimeUnit.MILLISECONDS) } catch (e: Exception) { f.cancel(true); null }
    }
}

/**
 * The system NSD layer. API 34 and up use the newer [NsdManager.registerServiceInfoCallback] (no one-at-a-time limit,
 * and it can be stopped); older TVs (the Shields are API 30) use the old resolveService, kept one at a time by
 * [ResolveQueue].
 */
class AndroidNsdPort(
    private val nsd: NsdManager?,
    private val exec: Executor,
    /** Tests: the API level to act as (never above the real one: the newer path also checks the real level). */
    private val sdk: Int = Build.VERSION.SDK_INT,
    /** Tests: stands in for the old resolveService (API 30 path). */
    private val legacyResolve: ((NsdServiceInfo, NsdManager.ResolveListener) -> Unit)? = null,
    /** Tests: stand in for registerServiceInfoCallback and unregisterServiceInfoCallback (API 34+ path; the callback
     *  is an NsdManager.ServiceInfoCallback, typed Any so nothing here names an API 34 class below API 34). */
    private val registerCb: ((NsdServiceInfo, Executor, Any) -> Unit)? = null,
    private val unregisterCb: ((Any) -> Unit)? = null,
) : NsdPort {
    /** API 34+: a registered callback and whether it's finished (answered, failed or given up): the one that sets
     *  [done] first is the only one that unregisters it or reports. */
    private class Reg(val done: java.util.concurrent.atomic.AtomicBoolean = java.util.concurrent.atomic.AtomicBoolean()) { @Volatile var cb: Any? = null }
    private val callbacks = java.util.concurrent.ConcurrentHashMap<String, Reg>()

    @Suppress("DEPRECATION")
    private fun legacy(info: NsdServiceInfo, l: NsdManager.ResolveListener) {
        if (!me.proctor.shieldplayer.preview.NetGate.allowed("nsd-resolve")) throw IllegalStateException("preview")
        (nsd ?: throw IllegalStateException("no NsdManager")).resolveService(info, l)
    }

    @Suppress("DEPRECATION")
    override fun resolve(s: NsdSeen, ok: (NsdAnswer) -> Unit, fail: (Int) -> Unit) {
        if (!me.proctor.shieldplayer.preview.NetGate.allowed("nsd-resolve")) { fail(-1); return }
        val info = s.handle as? NsdServiceInfo ?: run { fail(-1); return }
        if (sdk >= 34 && Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            if (registerCb == null && nsd == null) { fail(-1); return }
            val reg = Reg()
            val cb = object : NsdManager.ServiceInfoCallback {
                override fun onServiceInfoCallbackRegistrationFailed(e: Int) {
                    if (!reg.done.compareAndSet(false, true)) return
                    callbacks.remove(s.name, reg); fail(e)
                }
                override fun onServiceUpdated(r: NsdServiceInfo) {
                    val a = answer(s.name, r)
                    if (a.address == null && a.hostName == null) return
                    if (!reg.done.compareAndSet(false, true)) return
                    // Re-check R1: whoever wins `done` always unregisters, whether or not the register call has returned.
                    callbacks.remove(s.name, reg)
                    unregister(this)
                    ok(a)
                }
                override fun onServiceLost() {}
                override fun onServiceInfoCallbackUnregistered() {}
            }
            // Re-check R1: in the map before the register, so a give-up (cancel) at any moment finds it; review L5: a
            // register that throws takes it out again.
            reg.cb = cb
            callbacks[s.name] = reg
            try {
                if (registerCb != null) registerCb.invoke(info, exec, cb) else nsd!!.registerServiceInfoCallback(info, exec, cb)
            } catch (e: Exception) { reg.done.set(true); callbacks.remove(s.name, reg); throw e }
        } else {
            // A new listener every call (retries too): NsdManager refuses a listener object that's already in use.
            val l = object : NsdManager.ResolveListener {
                override fun onResolveFailed(i: NsdServiceInfo, e: Int) = fail(e)
                override fun onServiceResolved(r: NsdServiceInfo) = ok(answer(s.name, r))
            }
            (legacyResolve ?: ::legacy)(info, l)
        }
    }

    override fun cancel(s: NsdSeen) {
        if (sdk < 34 || Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return
        val reg = callbacks.remove(s.name) ?: return
        // A late update after the give-up does nothing, and nothing is unregistered twice.
        if (reg.done.compareAndSet(false, true)) reg.cb?.let { unregister(it) }
    }

    private fun unregister(cb: Any) {
        runCatching {
            if (unregisterCb != null) unregisterCb.invoke(cb)
            else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) nsd?.unregisterServiceInfoCallback(cb as NsdManager.ServiceInfoCallback)
        }
    }

    @Suppress("DEPRECATION")
    internal fun answer(name: String, r: NsdServiceInfo): NsdAnswer {
        val addrs: List<InetAddress> = if (sdk >= 34 && Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) r.hostAddresses else listOfNotNull(r.host)
        val addr = (addrs.firstOrNull { it is Inet4Address } ?: addrs.firstOrNull())?.hostAddress
        val host = if (sdk >= 36 && Build.VERSION.SDK_INT >= 36) runCatching { r.hostname }.getOrNull() else null
        val attrs = runCatching { r.attributes.mapValues { String(it.value ?: ByteArray(0)).take(64) } }.getOrDefault(emptyMap())
        return NsdAnswer(name, addr, host, r.port, attrs)
    }

    companion object {
        /** The production queue: one scheduler thread for timers and callbacks; answers and lookups on [HostLookup.io]. */
        fun queue(nsd: NsdManager, sched: ScheduledExecutorService, deliver: (NsdAnswer) -> Unit) = ResolveQueue(
            AndroidNsdPort(nsd, sched), deliver,
            schedule = { ms, f -> sched.schedule({ runCatching(f) }, ms, TimeUnit.MILLISECONDS) },
            io = { f -> HostLookup.io.execute { runCatching(f) } })
    }
}

/**
 * 1.39.2 item 4: hub addresses this TV knows without mDNS: every address that proved itself as this TV's hub, and
 * every address our own hub's signed forwarding note gave. Newest first, home-network only, at most [MAX].
 * The hub's hello and prove answers carry no address list (only hub_id, name and keys), so these are all there is.
 * Every one still has to prove itself before it's used.
 */
object KnownHubs {
    const val MAX = 4
    fun parse(s: String?): List<String> = s.orEmpty().split('\n').map { it.trim() }.filter { it.isNotEmpty() && HubNet.privateUrl(it) }.distinct().take(MAX)
    fun add(cur: List<String>, url: String?): List<String> =
        if (url == null || !HubNet.privateUrl(url)) cur else (listOf(url) + cur.filter { it != url }).take(MAX)
    fun format(l: List<String>): String = l.joinToString("\n")
}

/** An mDNS answer as a found hub: the name in the safe set, an http:// home-network IP-literal address, or null. */
object HubDiscovery {
    /** Kept unless it's this TV's own built-in hub (a hub_id equal to ours). An ad with no hub_id (avahi's) is kept:
     *  1.39.1 dropped it, because null == null matched "our own hub" on a TV with no built-in hub. */
    fun keep(f: SyncManager.Found, ownHubId: String?): Boolean = f.hubId == null || f.hubId != ownHubId

    fun found(a: NsdAnswer): SyncManager.Found? {
        val host = a.address?.takeIf { HostLookup.isIpLiteral(it) } ?: return null
        // 1.39 second opinion Q1-3: an mDNS name is anyone's: the same 32-character safe set as a TV's name.
        val f = SyncManager.Found(me.proctor.shieldplayer.SetupCopy.safeHubName(a.name),
            "http://${if (host.contains(':')) "[$host]" else host}:${a.port}", a.attrs["hub_id"], a.attrs["replaces"])
        return f.takeIf { HubNet.privateUrl(it.url) }
    }
}
