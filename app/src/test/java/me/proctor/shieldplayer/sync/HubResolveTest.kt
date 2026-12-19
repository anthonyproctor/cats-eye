package me.proctor.shieldplayer.sync

import android.content.Context
import kotlinx.coroutines.runBlocking
import me.proctor.shieldplayer.Credentials
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.net.InetAddress
import java.net.SocketTimeoutException
import java.util.Collections
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * 1.39.2: a fake of Android 11's NsdManager as AOSP android11-release has it (review L1). One resolve per app at a
 * time: a resolve started while the slot is held fails ALREADY_ACTIVE. The slot is freed only by a callback (success or
 * failure), never on its own. [late] names answer after that many ms (freeing the slot then); [stuck] names never
 * answer, so the slot stays held for good (the wedged case below API 34). [answers] can change between resolves.
 */
private class FakeNsd(private val sched: ScheduledExecutorService, val answers: MutableMap<String, NsdAnswer>,
                      private val stuck: Set<String> = emptySet(), private val late: Map<String, Long> = emptyMap(),
                      private val answerMs: Long = 50) : NsdPort {
    val calls = Collections.synchronizedList(ArrayList<String>())
    val refused = AtomicInteger()
    @Volatile private var slot: String? = null

    @Synchronized override fun resolve(s: NsdSeen, ok: (NsdAnswer) -> Unit, fail: (Int) -> Unit) {
        calls += s.name
        if (slot != null) { refused.incrementAndGet(); sched.execute { fail(ResolveQueue.ALREADY_ACTIVE) }; return }
        slot = s.name
        if (s.name in stuck) return // never answers: the slot is never freed
        sched.schedule({
            val a = synchronized(this) { slot = null; answers[s.name] }
            a?.let(ok) ?: fail(0)
        }, late[s.name] ?: answerMs, TimeUnit.MILLISECONDS)
    }
}

private const val HUB = "192.168.50.36"
private const val HUB_URL = "http://$HUB:8765"

/** The two ads the living room TV saw on 12/19: the avahi one (a host name only) and the hub's own. */
private val avahiAd = NsdAnswer("Cats Eye hub on homeserver", null, "homeserver.local", 8765, mapOf("v" to "2"))
private val hubAd = NsdAnswer("raspberrypi", HUB, "catseye-0296ce48.local", 8765, mapOf("v" to "2", "hub_id" to "hubR"))

class ResolveQueueTest {
    private val sched = Executors.newScheduledThreadPool(2)
    @After fun stop() { sched.shutdownNow() }

    private fun queue(port: NsdPort, out: MutableList<NsdAnswer>, lookup: (String) -> String? = { null }, timeoutMs: Long = ResolveQueue.TIMEOUT_MS) =
        ResolveQueue(port, { synchronized(out) { out += it } }, lookup,
            schedule = { ms, f -> sched.schedule({ runCatching(f) }, ms, TimeUnit.MILLISECONDS) },
            io = { f -> sched.execute { runCatching(f) } }, timeoutMs = timeoutMs)

    private fun waitFor(ms: Long, cond: () -> Boolean): Boolean {
        val end = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < end) { if (cond()) return true; Thread.sleep(10) }
        return cond()
    }

    @Test fun twoServicesResolveOneAtATimeAndAlreadyActiveIsRetried() {
        // The first resolve answers late (after the queue gave up on it at 300 ms), holding the system's slot until then,
        // so the second is refused ALREADY_ACTIVE at first and goes through on a retry. The late answer still counts.
        val port = FakeNsd(sched, mutableMapOf(avahiAd.name to avahiAd.copy(address = HUB), hubAd.name to hubAd), late = mapOf(avahiAd.name to 500L))
        val out = ArrayList<NsdAnswer>()
        val q = queue(port, out, timeoutMs = 300)
        q.found(NsdSeen(avahiAd.name)); q.found(NsdSeen(hubAd.name))
        assertTrue("both resolved: $out", waitFor(4_000) { synchronized(out) { out.size == 2 } })
        assertTrue("the second was refused at least once, then retried: ${port.calls}", port.refused.get() >= 1)
        assertEquals(port.refused.get() + 2, port.calls.size)
        assertTrue(waitFor(500) { q.idle() })
        assertEquals(0, q.unresolved())
    }

    @Test fun alreadyActiveIsRetriedOnlyAFewTimes() {
        val never = object : NsdPort {
            val calls = AtomicInteger()
            override fun resolve(s: NsdSeen, ok: (NsdAnswer) -> Unit, fail: (Int) -> Unit) { calls.incrementAndGet(); sched.execute { fail(ResolveQueue.ALREADY_ACTIVE) } }
        }
        val q = queue(never, ArrayList())
        q.found(NsdSeen("x"))
        assertTrue(waitFor(5_000) { q.idle() })
        Thread.sleep(400)
        assertEquals("one try and ${ResolveQueue.MAX_RETRIES} retries", 1 + ResolveQueue.MAX_RETRIES, never.calls.get())
        assertEquals(1, q.unresolved())
    }

    @Test fun anAnswerWithNoAddressIsLookedUpByHostName() {
        val looked = Collections.synchronizedList(ArrayList<String>())
        val out = ArrayList<NsdAnswer>()
        val noHost = NsdAnswer("bare", null, null, 8765)
        val q = queue(FakeNsd(sched, mutableMapOf(avahiAd.name to avahiAd, noHost.name to noHost)), out,
            lookup = { h -> looked += h; if (h == "homeserver.local") HUB else null })
        q.found(NsdSeen(avahiAd.name)); q.found(NsdSeen(noHost.name))
        assertTrue(waitFor(3_000) { synchronized(out) { out.isNotEmpty() } && q.idle() })
        Thread.sleep(200)
        assertEquals(listOf("homeserver.local"), looked.toList())
        assertEquals("only the looked-up one is delivered", 1, out.size)
        assertEquals(HUB, out[0].address)
        val f = HubDiscovery.found(out[0])!!
        assertEquals(HUB_URL, f.url)
        assertNull("the avahi ad carries no hub id", f.hubId)
    }

    @Test fun aHostNameThatLooksUpToAPublicAddressIsDropped() {
        val out = ArrayList<NsdAnswer>()
        val q = queue(FakeNsd(sched, mutableMapOf(avahiAd.name to avahiAd)), out, lookup = { "203.0.113.9" })
        q.found(NsdSeen(avahiAd.name))
        assertTrue(waitFor(3_000) { synchronized(out) { out.isNotEmpty() } })
        assertNull("HubNet.privateUrl: home-network IP literals only", HubDiscovery.found(out[0]))
        assertNull(HubDiscovery.found(NsdAnswer("n", "homeserver.local", null, 8765)))
    }

    @Test fun aResolveThatNeverAnswersIsGivenUpAndTheNextRuns() {
        val out = ArrayList<NsdAnswer>()
        val port = FakeNsd(sched, mutableMapOf(hubAd.name to hubAd, avahiAd.name to avahiAd.copy(address = HUB)), late = mapOf(avahiAd.name to 1_000L))
        val q = queue(port, out, timeoutMs = 300)
        q.found(NsdSeen(avahiAd.name)); q.found(NsdSeen(hubAd.name))
        // The slot frees at 1 s (the late answer); the second, refused until then, resolves on a retry.
        assertTrue("the second resolved after the first was given up: $out", waitFor(3_000) { synchronized(out) { out.any { it.name == hubAd.name } } })
        assertTrue(waitFor(1_000) { q.idle() })
        assertTrue(q.resolveAgain())
        assertTrue(waitFor(2_000) { port.calls.count { it == avahiAd.name } == 2 })
    }

    @Test fun theSameServiceFoundWhileQueuedOrRunningResolvesOnce() {
        val out = ArrayList<NsdAnswer>()
        val port = FakeNsd(sched, mutableMapOf(hubAd.name to hubAd))
        val q = queue(port, out)
        repeat(3) { q.found(NsdSeen(hubAd.name)) }
        assertTrue(waitFor(2_000) { synchronized(out) { out.size == 1 } && q.idle() })
        Thread.sleep(150)
        assertEquals(1, port.calls.size)
    }

    /** Review M2: the hub lost power (no goodbye) and came back on a new address under the same name. Found again, or
     *  asked again by recovery, it's resolved again and the new address is learned. */
    @Test fun aHubBackAtANewAddressIsLearnedAgain() {
        val out = ArrayList<NsdAnswer>()
        val port = FakeNsd(sched, mutableMapOf(hubAd.name to hubAd))
        val q = queue(port, out)
        q.found(NsdSeen(hubAd.name))
        assertTrue(waitFor(2_000) { synchronized(out) { out.size == 1 } && q.idle() })
        port.answers[hubAd.name] = hubAd.copy(address = "192.168.50.41")
        q.found(NsdSeen(hubAd.name)) // a fresh onServiceFound for a name already resolved
        assertTrue(waitFor(2_000) { synchronized(out) { out.size == 2 } && q.idle() })
        assertEquals("192.168.50.41", out[1].address)
        port.answers[hubAd.name] = hubAd.copy(address = "192.168.50.42")
        assertTrue("recovery re-queues resolved services too", q.resolveAgain())
        assertTrue(waitFor(2_000) { synchronized(out) { out.size == 3 } && q.idle() })
        assertEquals("192.168.50.42", out[2].address)
        assertEquals(3, port.calls.size)
    }

    /** Real timings: the first resolve answers only at 2.5 s (past the 2 s give-up), holding the system's one slot till
     *  then; the second is refused ALREADY_ACTIVE until then and resolves on a retry. Recovery finds the hub inside 5 s. */
    @Test fun recoveryFindsTheHubInUnderFiveSeconds() {
        val found = java.util.concurrent.atomic.AtomicReference<List<SyncManager.Found>>(emptyList())
        val port = FakeNsd(sched, mutableMapOf(hubAd.name to hubAd, avahiAd.name to avahiAd), late = mapOf(avahiAd.name to 2_500L))
        val q = ResolveQueue(port, { a -> HubDiscovery.found(a)?.let { f -> found.updateAndGet { DiscoveredList.answer(it, f) } } },
            lookup = { null }, schedule = { ms, f -> sched.schedule({ runCatching(f) }, ms, TimeUnit.MILLISECONDS) },
            io = { f -> sched.execute { runCatching(f) } })
        val t0 = System.currentTimeMillis()
        val f0 = q.succeeded
        q.found(NsdSeen(avahiAd.name)); q.found(NsdSeen(hubAd.name))
        val proved = ArrayList<String>()
        val url = HubRecovery.find("http://192.168.50.218:8765", { found.get() }, "hubR",
            prove = { u -> proved += u; u == HUB_URL }, settled = { q.succeeded > f0 })
        val took = System.currentTimeMillis() - t0
        assertEquals(HUB_URL, url)
        assertTrue("found in $took ms", took < HubRecovery.WAIT_MS)
        assertEquals(listOf(HUB_URL), proved)
        assertTrue("the second resolve was refused, then retried", port.refused.get() >= 1)
    }

    /** Review L1: below API 34 a resolve whose address never comes back holds the system slot for the life of the
     *  process: every later resolve is refused. Recovery still finds the hub, through an address this TV knows. */
    @Test fun aSlotThatNeverFreesStillRecoversThroughAKnownAddress() {
        val found = java.util.concurrent.atomic.AtomicReference<List<SyncManager.Found>>(emptyList())
        val port = FakeNsd(sched, mutableMapOf(hubAd.name to hubAd), stuck = setOf(avahiAd.name))
        val q = ResolveQueue(port, { a -> HubDiscovery.found(a)?.let { f -> found.updateAndGet { DiscoveredList.answer(it, f) } } },
            lookup = { null }, schedule = { ms, f -> sched.schedule({ runCatching(f) }, ms, TimeUnit.MILLISECONDS) },
            io = { f -> sched.execute { runCatching(f) } })
        val t0 = System.currentTimeMillis()
        val f0 = q.succeeded
        q.found(NsdSeen(avahiAd.name)); q.found(NsdSeen(hubAd.name))
        val proved = ArrayList<String>()
        val url = HubRecovery.find("http://192.168.50.218:8765", { found.get() }, "hubR",
            prove = { u -> proved += u; u == HUB_URL }, known = { listOf("http://192.168.50.218:8765", HUB_URL) },
            settled = { q.succeeded > f0 })
        val took = System.currentTimeMillis() - t0
        assertEquals(HUB_URL, url)
        assertTrue("found in $took ms", took < HubRecovery.WAIT_MS)
        assertTrue("nothing came from mDNS", found.get().isEmpty())
        assertTrue("the queue gives the refused ad up", waitFor(6_000) { q.idle() })
        assertEquals("the hub's ad was refused every time: ${port.calls}", 1 + ResolveQueue.MAX_RETRIES, port.refused.get())
    }
}

class ResolveQueueRecheckTest {
    private val sched = Executors.newScheduledThreadPool(2)
    @After fun stop() { sched.shutdownNow() }

    /** Re-check R3: the hub's own ad is queued behind two slow ads that fail (one fast, one at 3 s), and this TV knows
     *  two dead addresses (each costs a 3.4 s connect timeout). The mDNS hub is still found inside the deadline. */
    @Test fun theHubsAdBehindSlowFailingAdsStillBeatsDeadKnownAddresses() {
        val found = java.util.concurrent.atomic.AtomicReference<List<SyncManager.Found>>(emptyList())
        val port = FakeNsd(sched, mutableMapOf(hubAd.name to hubAd), late = mapOf("printer" to 100L, "nas" to 3_000L))
        val q = ResolveQueue(port, { a -> HubDiscovery.found(a)?.let { f -> found.updateAndGet { DiscoveredList.answer(it, f) } } },
            lookup = { null }, schedule = { ms, f -> sched.schedule({ runCatching(f) }, ms, TimeUnit.MILLISECONDS) },
            io = { f -> sched.execute { runCatching(f) } }, timeoutMs = 5_000)
        val t0 = System.currentTimeMillis()
        val s0 = q.succeeded
        q.found(NsdSeen("printer")); q.found(NsdSeen("nas")); q.found(NsdSeen(hubAd.name))
        val tried = ArrayList<Pair<String, Long>>()
        val url = HubRecovery.find("http://192.168.50.218:8765", { found.get() }, "hubR",
            prove = { u -> tried += u to (System.currentTimeMillis() - t0); if (u == HUB_URL) true else { Thread.sleep(3_400); false } },
            known = { listOf("http://192.168.50.40:8765", "http://192.168.50.41:8765") }, settled = { q.succeeded > s0 })
        val took = System.currentTimeMillis() - t0
        assertEquals("tried $tried", HUB_URL, url)
        assertTrue("found in $took ms: $tried", took < HubRecovery.WAIT_MS)
        assertTrue("at most one dead known address first: $tried", tried.size <= 2)
    }

    /** Re-check R3: a resolve that answers is counted only after its answer has been delivered. */
    @Test fun anAnswerIsDeliveredBeforeItIsCounted() {
        val delivered = java.util.concurrent.atomic.AtomicInteger()
        val seenAtCount = Collections.synchronizedList(ArrayList<Int>())
        lateinit var q: ResolveQueue
        q = ResolveQueue(FakeNsd(sched, mutableMapOf(hubAd.name to hubAd)), { Thread.sleep(200); delivered.incrementAndGet() },
            lookup = { null }, schedule = { ms, f -> sched.schedule({ runCatching(f) }, ms, TimeUnit.MILLISECONDS) },
            io = { f -> sched.execute { runCatching(f) } })
        q.found(NsdSeen(hubAd.name))
        val end = System.currentTimeMillis() + 2_000
        while (q.succeeded == 0 && System.currentTimeMillis() < end) { seenAtCount += delivered.get(); Thread.sleep(5) }
        assertEquals(1, q.succeeded)
        assertEquals("delivered by the time it counted", 1, delivered.get())
        assertEquals(1, q.finished)
    }

    /** Re-check nit: a late answer for a name that was queued again leaves it queued: one more resolve, not two. */
    @Test fun aLateAnswerDoesntQueueANameTwice() {
        val out = Collections.synchronizedList(ArrayList<NsdAnswer>())
        val port = FakeNsd(sched, mutableMapOf(hubAd.name to hubAd), late = mapOf(hubAd.name to 400L))
        val q = ResolveQueue(port, { out += it }, lookup = { null },
            schedule = { ms, f -> sched.schedule({ runCatching(f) }, ms, TimeUnit.MILLISECONDS) },
            io = { f -> sched.execute { runCatching(f) } }, timeoutMs = 100, retryDelayMs = 200)
        q.found(NsdSeen(hubAd.name))
        Thread.sleep(150) // given up at 100 ms; the system still holds the slot until 400 ms
        q.found(NsdSeen(hubAd.name)) // queued again; its first try is refused ALREADY_ACTIVE and retried
        Thread.sleep(400) // the late answer lands while the name is queued or running again
        q.found(NsdSeen(hubAd.name))
        q.resolveAgain()
        val end = System.currentTimeMillis() + 4_000
        while (!q.idle() && System.currentTimeMillis() < end) Thread.sleep(20)
        Thread.sleep(300)
        assertTrue(q.idle())
        val resolves = port.calls.size - port.refused.get()
        assertTrue("one late answer, then at most two more real resolves: ${port.calls} refused ${port.refused.get()}", resolves <= 3)
    }
}

class HubRecoveryKnownTest {
    private val saved = "http://192.168.50.218:8765"

    @Test fun knownAddressesAreTriedWhenMdnsFindsNothing() {
        var clock = 0L
        val tried = ArrayList<String>()
        val url = HubRecovery.find(saved, { emptyList() }, "hubR", prove = { u -> tried += u; u == HUB_URL },
            sleep = { clock += it }, now = { clock }, known = { listOf(saved, "http://192.168.50.99:8765", HUB_URL) })
        assertEquals(HUB_URL, url)
        assertEquals("the saved address isn't asked again; the others in order", listOf("http://192.168.50.99:8765", HUB_URL), tried)
    }

    @Test fun knownAddressesWaitForDiscoveryFirst() {
        var clock = 0L
        val tried = ArrayList<Pair<String, Long>>()
        HubRecovery.find(saved, { emptyList() }, "hubR", prove = { u -> tried += u to clock; false },
            sleep = { clock += it }, now = { clock }, known = { listOf(HUB_URL) }, settled = { false })
        assertEquals(1, tried.size)
        assertTrue("not before ${HubRecovery.KNOWN_AFTER_MS} ms: ${tried[0].second}", tried[0].second >= HubRecovery.KNOWN_AFTER_MS)
        assertTrue(tried[0].second < HubRecovery.WAIT_MS / 2)
    }

    /** Review M1: two dead known addresses (each costs a 3.5 s connect timeout) and a live mDNS answer at about 1 s.
     *  The mDNS hub is used, inside the deadline, whatever state the resolves are in. */
    @Test fun deadKnownAddressesNeverStarveALiveMdnsAnswer() {
        val dead = listOf("http://192.168.50.40:8765", "http://192.168.50.41:8765")
        for ((settledNow, arrives) in listOf(false to 1_000L, true to 1_000L, false to 1_500L, true to 300L)) {
            var clock = 0L
            val tried = ArrayList<Pair<String, Long>>()
            val url = HubRecovery.find(saved, { if (clock >= arrives) listOf(SyncManager.Found("raspberrypi", HUB_URL, "hubR", null)) else emptyList() }, "hubR",
                prove = { u -> tried += u to clock; if (u == HUB_URL) true else { clock += 3_500; false } },
                sleep = { clock += it }, now = { clock }, known = { dead }, settled = { settledNow })
            val case = "settled=$settledNow, mDNS at $arrives ms: $tried"
            assertEquals(case, HUB_URL, url)
            assertTrue(case, tried.last().second < HubRecovery.WAIT_MS)
            assertTrue("at most one dead known address before it: $case", tried.size <= 2)
        }
    }

    @Test fun knownAddressesGetAtMostTheirShareOfTries() {
        var clock = 0L
        val tried = ArrayList<String>()
        val known = (40..45).map { "http://192.168.50.$it:8765" }
        HubRecovery.find(saved, { emptyList() }, "hubR", prove = { u -> tried += u; clock += 100; false },
            sleep = { clock += it }, now = { clock }, known = { known })
        assertEquals(known.take(HubRecovery.MAX_KNOWN_TRIES), tried)
    }

    @Test fun anUnprovenKnownAddressIsNeverUsed() {
        var clock = 0L
        val tried = ArrayList<String>()
        val url = HubRecovery.find(saved, { emptyList() }, "hubR", prove = { u -> tried += u; false },
            sleep = { clock += it }, now = { clock }, known = { listOf("http://192.168.50.66:8765", "http://8.8.8.8:8765") })
        assertNull(url)
        assertEquals("a public address isn't even asked", listOf("http://192.168.50.66:8765"), tried)
    }

    @Test fun knownHubsKeepHomeAddressesNewestFirst() {
        var l = KnownHubs.parse(null)
        l = KnownHubs.add(l, saved); l = KnownHubs.add(l, HUB_URL); l = KnownHubs.add(l, "http://8.8.8.8:8765"); l = KnownHubs.add(l, saved)
        assertEquals(listOf(saved, HUB_URL), l)
        repeat(6) { l = KnownHubs.add(l, "http://192.168.50.${10 + it}:8765") }
        assertEquals(KnownHubs.MAX, l.size)
        assertEquals(l, KnownHubs.parse(KnownHubs.format(l) + "\nhttp://example.com:8765"))
        assertFalse(HostLookup.isIpLiteral("homeserver.local"))
        assertTrue(HostLookup.isIpLiteral(HUB))
        assertTrue(HostLookup.isIpLiteral("fe80::1%wlan0"))
    }
}

private object KHubs {
    const val SAVED = "http://192.168.1.218:8765"
    const val KNOWN = "http://192.168.1.36:8765"
    val own = Credentials("demo-public", "demo", "made-up")
    fun hub(id: String, seed: Byte) = HubCore(id, "Cats Eye hub", ByteArray(32) { seed }).apply {
        writeSecrets(Json.obj("logins" to listOf(mapOf("id" to "L1", "label" to "Main", "server" to "demo-public", "username" to "demo", "password" to "made-up"))))
    }
    fun transport(h: HubCore) = HubTransport { m, p, b, hd -> h.handle(m, p, hd.mapKeys { it.key.lowercase() }, b, InetAddress.getByName("192.168.1.9")) }
}

/** 1.39.2 item 4, end to end: mDNS finds nothing; an address this TV knows holds its hub, proves itself, and the play works. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class KnownHubRecoveryTest {
    @Test fun aPlayFindsTheHubAtAKnownAddressWithoutMdns() = runBlocking {
        val ctx: Context = org.robolectric.RuntimeEnvironment.getApplication()
        val sync = SyncManager.get(ctx)
        val h = KHubs.hub("hubR", 7)
        val transports = HashMap<String, HubTransport>()
        transports[KHubs.SAVED] = KHubs.transport(h)
        sync.transportFor = { u -> transports[u] ?: HubTransport { _, _, _, _ -> throw java.net.ConnectException("no route") } }
        sync.pair(KHubs.SAVED, h.currentCode(), "Living room")
        ctx.getSharedPreferences("sync", Context.MODE_PRIVATE).edit().putString("known_hub_urls", "${KHubs.KNOWN}\n${KHubs.SAVED}").commit()
        transports[KHubs.SAVED] = HubTransport { _, _, _, _ -> throw SocketTimeoutException("Read timed out") } // the old relay, off
        transports[KHubs.KNOWN] = KHubs.transport(h)
        sync.discovered.value = emptyList()
        val t0 = System.currentTimeMillis()
        val a = sync.acquire(KHubs.own, "live")
        assertTrue("the play got a lease: $a", a is SyncManager.Access.Ok && a.leaseId != null)
        assertTrue("inside 5 s", System.currentTimeMillis() - t0 < HubRecovery.WAIT_MS)
        assertEquals(KHubs.KNOWN, sync.hubUrl)
    }
}

/** 1.39.2: an address this TV knows that now holds something else (no key for this TV) is never used. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class UnprovenKnownHubTest {
    @Test fun aKnownAddressThatDoesntProveIsNotUsed() = runBlocking {
        val ctx: Context = org.robolectric.RuntimeEnvironment.getApplication()
        val sync = SyncManager.get(ctx)
        val h = KHubs.hub("hubR", 7)
        val transports = HashMap<String, HubTransport>()
        transports[KHubs.SAVED] = KHubs.transport(h)
        sync.transportFor = { u -> transports[u] ?: HubTransport { _, _, _, _ -> throw java.net.ConnectException("no route") } }
        sync.pair(KHubs.SAVED, h.currentCode(), "Office")
        val pin = sync.hubFingerprint
        ctx.getSharedPreferences("sync", Context.MODE_PRIVATE).edit().putString("known_hub_urls", KHubs.KNOWN).commit()
        transports[KHubs.SAVED] = HubTransport { _, _, _, _ -> throw SocketTimeoutException("Read timed out") }
        var asked = 0
        val impostor = KHubs.transport(KHubs.hub("hubX", 9))
        transports[KHubs.KNOWN] = HubTransport { m, p, b, hd -> asked++; impostor.call(m, p, b, hd) }
        sync.discovered.value = emptyList()
        val a = sync.acquire(KHubs.own, "live")
        assertTrue("asked to prove itself", asked > 0)
        assertTrue("no lease from it: $a", a !is SyncManager.Access.Ok || a.leaseId == null)
        assertEquals("never moved to it", KHubs.SAVED, sync.hubUrl)
        assertEquals("never pinned its keys", pin, sync.hubFingerprint)
    }
}

/** Review L1: the API 30 path of the real adapter: a new listener per call, and what a resolve's answer maps to. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AndroidNsdPortApi30Test {
    @Test fun eachResolveGetsItsOwnListenerAndTheAnswerMaps() {
        val listeners = ArrayList<android.net.nsd.NsdManager.ResolveListener>()
        val nsdPort = AndroidNsdPort(null, Executors.newSingleThreadExecutor(), sdk = 30, legacyResolve = { _, l -> listeners += l })
        val info = android.net.nsd.NsdServiceInfo().apply { serviceName = "raspberrypi"; serviceType = "_catseye._tcp." }
        val oks = ArrayList<NsdAnswer>(); val fails = ArrayList<Int>()
        nsdPort.resolve(NsdSeen("raspberrypi", info), { oks += it }, { fails += it })
        nsdPort.resolve(NsdSeen("raspberrypi", info), { oks += it }, { fails += it }) // a retry
        assertEquals(2, listeners.size)
        assertTrue("a new listener object per call", listeners[0] !== listeners[1])
        listeners[0].onResolveFailed(info, ResolveQueue.ALREADY_ACTIVE)
        assertEquals(listOf(ResolveQueue.ALREADY_ACTIVE), fails)
        @Suppress("DEPRECATION")
        val r = android.net.nsd.NsdServiceInfo().apply {
            serviceName = "raspberrypi"; port = 8765; host = InetAddress.getByName(HUB)
            setAttribute("v", "2"); setAttribute("hub_id", "hubR")
        }
        listeners[1].onServiceResolved(r)
        assertEquals(1, oks.size)
        assertEquals(NsdAnswer("raspberrypi", HUB, null, 8765, mapOf("v" to "2", "hub_id" to "hubR")), oks[0])
        assertEquals(HUB_URL, HubDiscovery.found(oks[0])!!.url)
        // A resolve with no host (what a lost address looks like) gives no address and is not delivered as a hub.
        assertNull(HubDiscovery.found(nsdPort.answer("x", android.net.nsd.NsdServiceInfo().apply { serviceName = "x"; port = 8765 })))
    }

    @Test fun aServiceWithoutItsSystemObjectFails() {
        val nsdPort = AndroidNsdPort(null, Executors.newSingleThreadExecutor(), sdk = 30, legacyResolve = { _, _ -> error("not called") })
        val fails = ArrayList<Int>()
        nsdPort.resolve(NsdSeen("x", "not an NsdServiceInfo"), { }, { fails += it })
        assertEquals(listOf(-1), fails)
    }
}

/** Review L1: SyncManager.answered(): an ad with no hub_id is kept (1.39.1 dropped it); our own hub's ad is not. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AnsweredTest {
    @Test fun anAdWithNoHubIdIsKeptOnATvWithoutABuiltInHub() {
        val ctx: Context = org.robolectric.RuntimeEnvironment.getApplication()
        val sync = SyncManager.get(ctx)
        sync.discovered.value = emptyList()
        sync.answered(avahiAd.copy(address = HUB))
        assertEquals(listOf(SyncManager.Found("Cats Eye hub on homeserver", HUB_URL, null, null)), sync.discovered.value)
        sync.answered(avahiAd.copy(name = "public", address = "203.0.113.9"))
        sync.answered(avahiAd.copy(name = "named only", address = null))
        assertEquals("a public or unresolved one isn't", 1, sync.discovered.value.size)
    }

    @Test fun ourOwnHubsAdIsDropped() {
        val own = SyncManager.Found("Hub TV", HUB_URL, "hubP", null)
        assertFalse(HubDiscovery.keep(own, "hubP"))
        assertTrue(HubDiscovery.keep(own, "hubQ"))
        assertTrue(HubDiscovery.keep(own, null))
        assertTrue("no hub_id: kept, with or without a built-in hub", HubDiscovery.keep(own.copy(hubId = null), "hubP"))
        assertTrue(HubDiscovery.keep(own.copy(hubId = null), null))
    }
}

/** Re-check R1: the API 34+ path. Whoever finishes first unregisters the callback, exactly once, whether the answer
 *  comes before the register call returns, after it, or after a give-up; a register that throws leaves nothing. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AndroidNsdPortApi34Test {
    private fun info(name: String) = android.net.nsd.NsdServiceInfo().apply { serviceName = name; serviceType = "_catseye._tcp." }
    @Suppress("DEPRECATION")
    private fun answerInfo() = android.net.nsd.NsdServiceInfo().apply {
        serviceName = "raspberrypi"; port = 8765; hostAddresses = listOf(InetAddress.getByName(HUB)); setAttribute("hub_id", "hubR")
    }

    @Test fun anAnswerBeforeTheRegisterReturnsIsUnregisteredOnce() {
        val unregistered = ArrayList<Any>()
        val oks = ArrayList<NsdAnswer>()
        val nsdPort = AndroidNsdPort(null, { it.run() }, sdk = 36,
            registerCb = { _, _, cb -> (cb as android.net.nsd.NsdManager.ServiceInfoCallback).onServiceUpdated(answerInfo()) },
            unregisterCb = { unregistered += it })
        nsdPort.resolve(NsdSeen("raspberrypi", info("raspberrypi")), { oks += it }, { error("no failure") })
        assertEquals(1, oks.size)
        assertEquals(HUB, oks[0].address)
        assertEquals("hubR", oks[0].attrs["hub_id"])
        assertEquals("unregistered exactly once", 1, unregistered.size)
        nsdPort.cancel(NsdSeen("raspberrypi"))
        assertEquals("a give-up after the answer doesn't unregister again", 1, unregistered.size)
    }

    @Test fun anAnswerAfterTheRegisterIsUnregisteredOnceAndALaterUpdateIsIgnored() {
        val unregistered = ArrayList<Any>()
        var cb: android.net.nsd.NsdManager.ServiceInfoCallback? = null
        val oks = ArrayList<NsdAnswer>()
        val nsdPort = AndroidNsdPort(null, { it.run() }, sdk = 36,
            registerCb = { _, _, c -> cb = c as android.net.nsd.NsdManager.ServiceInfoCallback }, unregisterCb = { unregistered += it })
        nsdPort.resolve(NsdSeen("raspberrypi", info("raspberrypi")), { oks += it }, { error("no failure") })
        cb!!.onServiceUpdated(android.net.nsd.NsdServiceInfo().apply { serviceName = "raspberrypi"; port = 8765 }) // no address yet
        assertEquals(0, oks.size)
        cb!!.onServiceUpdated(answerInfo())
        cb!!.onServiceUpdated(answerInfo())
        assertEquals(1, oks.size)
        assertEquals(listOf<Any>(cb!!), unregistered)
    }

    @Test fun aGiveUpUnregistersAndALateAnswerDoesNothing() {
        val unregistered = ArrayList<Any>()
        var cb: android.net.nsd.NsdManager.ServiceInfoCallback? = null
        val oks = ArrayList<NsdAnswer>()
        val nsdPort = AndroidNsdPort(null, { it.run() }, sdk = 36,
            registerCb = { _, _, c -> cb = c as android.net.nsd.NsdManager.ServiceInfoCallback }, unregisterCb = { unregistered += it })
        nsdPort.resolve(NsdSeen("raspberrypi", info("raspberrypi")), { oks += it }, { error("no failure") })
        nsdPort.cancel(NsdSeen("raspberrypi"))
        assertEquals(listOf<Any>(cb!!), unregistered)
        cb!!.onServiceUpdated(answerInfo())
        assertEquals("a late answer after the give-up is dropped", 0, oks.size)
        assertEquals("and not unregistered twice", 1, unregistered.size)
    }

    @Test fun aRegisterThatThrowsLeavesNothingBehind() {
        val unregistered = ArrayList<Any>()
        val nsdPort = AndroidNsdPort(null, { it.run() }, sdk = 36,
            registerCb = { _, _, _ -> throw IllegalArgumentException("too many") }, unregisterCb = { unregistered += it })
        assertTrue(runCatching { nsdPort.resolve(NsdSeen("x", info("x")), { }, { }) }.isFailure)
        nsdPort.cancel(NsdSeen("x"))
        assertEquals("nothing registered, nothing to unregister", 0, unregistered.size)
    }
}

/** Re-check R2: answers delivered in parallel all land in the list (no lost update). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ParallelAnswersTest {
    @Test fun parallelAnswersAreAllKept() {
        val ctx: Context = org.robolectric.RuntimeEnvironment.getApplication()
        val sync = SyncManager.get(ctx)
        repeat(20) { round ->
            sync.discovered.value = emptyList()
            val pool = Executors.newFixedThreadPool(8)
            val go = java.util.concurrent.CountDownLatch(1)
            val n = 24
            val done = (1..n).map { i -> pool.submit { go.await(); sync.answered(NsdAnswer("hub $i", "192.168.7.$i", null, 8765, mapOf("hub_id" to "h$i"))) } }
            go.countDown(); done.forEach { it.get(5, TimeUnit.SECONDS) }
            pool.shutdown()
            assertEquals("round $round: every answer kept", n, sync.discovered.value.size)
        }
    }
}
