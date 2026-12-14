package me.proctor.shieldplayer.sync

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import me.proctor.shieldplayer.AccountCheck
import me.proctor.shieldplayer.Credentials
import me.proctor.shieldplayer.DecoderProbe
import me.proctor.shieldplayer.StreamSlot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

/**
 * 1.35 multiview Part 1, the TV side (ideas multiview design section 1, second opinion 1, 2, 3, 5, 6, 7, 8). The hub
 * side is hub/test_catseye_hub.py MultiviewLeaseTest. Fakes only: no real login is used anywhere here.
 */
class MultiviewLeaseTest {
    private val a = PoolLogin("L1", "KTV 1", "http://ktv.example", "fake-user-1", "fake-pass-1")
    private val b = PoolLogin("L2", "KTV 2", "http://ktv.example", "fake-user-2", "fake-pass-2")
    private val tileA = Multiview.TileA("A1", "L1", HubLogins.key(a.server, a.username))
    private val busy = AccountCheck(authOk = true, active = true, maxConnections = 1, activeConnections = 1)
    private val free = AccountCheck(authOk = true, active = true, maxConnections = 1, activeConnections = 0)

    /** A stand-in for the hub's lease routes. */
    private class FakeApi(var leaseAnswer: () -> SyncClient.LeaseResult) : Multiview.Api {
        val leases = ArrayList<Triple<String, List<String>, String?>>()
        val released = ArrayList<String>()
        var claims = ArrayDeque<Pair<Int?, SyncClient.LeaseResult?>>()
        var claimCount = 0
        override fun lease(purpose: String, exclude: List<String>, host: String?): SyncClient.LeaseResult { leases += Triple(purpose, exclude, host); return leaseAnswer() }
        override fun claim(leaseId: String, onWait: (Int) -> Unit): SyncClient.LeaseResult? {
            claimCount++
            val (w, r) = claims.removeFirstOrNull() ?: (null to null)
            if (r == null && w != null) onWait(w)
            return r
        }
        override fun release(leaseId: String) { released += leaseId }
    }

    private class Clock { var t = 1_000_000L }

    private fun got(l: PoolLogin, id: String = "B1", settle: Long = 0) = SyncClient.LeaseResult.Got(id, l, 45_000, 2_000, settle)
    private fun pending(id: String = "B1") = SyncClient.LeaseResult.Pending(id, "L2", 500, 45_000, 2_000)

    private fun run(api: Multiview.Api?, clientMode: Boolean = true, tile: Multiview.TileA? = tileA, probe: () -> Boolean = { true },
                    check: (PoolLogin) -> AccountCheck? = { free }, alive: () -> Boolean = { true }, waits: MutableList<Int> = ArrayList(),
                    held: MutableSet<String> = LinkedHashSet(), clock: Clock = Clock(), slept: MutableList<Long> = ArrayList()) =
        Multiview.acquire(clientMode, api, tile, "ktv.example", "Living room", probe, check, alive, { waits += it },
            onLease = { held += it }, onReleased = { held -= it }, sleep = { slept += it; clock.t += it }, now = { clock.t })

    // ---------------------------------------------------------------- second opinion 1: a real hub lease only

    @Test fun tileBNeedsAHubClientModeAndTileAOnAHubLease() {
        val api = FakeApi { got(b) }
        assertEquals(Multiview.Result.Refused(Multiview.Refusal.NO_HUB), run(api, clientMode = false))
        assertEquals(Multiview.Result.Refused(Multiview.Refusal.NO_TILE_A_LEASE), run(api, tile = Multiview.TileA(null, null, null)))
        assertEquals(Multiview.Result.Refused(Multiview.Refusal.NO_TILE_A_LEASE), run(api, tile = null))
        assertEquals(Multiview.Result.Refused(Multiview.Refusal.HUB_DOWN), run(null))
        assertTrue("no lease asked for when refused up front", api.leases.isEmpty())
    }

    @Test fun hubDownOrNoLoginsNeverFallsBackToThisTvsOwnLogin() {
        val down = FakeApi { throw IOException("unreachable") }
        assertEquals(Multiview.Result.Refused(Multiview.Refusal.HUB_DOWN), run(down))
        val none = FakeApi { SyncClient.LeaseResult.NoLogins }
        assertEquals(Multiview.Result.Refused(Multiview.Refusal.NO_LOGINS), run(none))
        // The single-stream path plays this TV's own login on NoLogins; tile B never does: no Ok without a lease id.
        for (r in listOf(run(down), run(none))) assertFalse(r is Multiview.Result.Ok)
    }

    @Test fun tileBAsksForAMultiviewLeaseExcludingTileAsLogin() {
        val api = FakeApi { got(b) }
        val held = LinkedHashSet<String>()
        val r = run(api, held = held) as Multiview.Result.Ok
        assertEquals(listOf(Triple("multiview", listOf("L1"), "ktv.example")), api.leases)
        assertEquals(Credentials("http://ktv.example", "fake-user-2", "fake-pass-2"), r.creds)
        assertEquals("B1", r.leaseId); assertEquals("L2", r.loginId)
        assertEquals(setOf("B1"), held)
    }

    @Test fun tileAsLoginIsRefusedEvenIfTheHubHandsItBack() {
        val same = FakeApi { got(a) }
        val held = LinkedHashSet<String>()
        assertEquals(Multiview.Result.Refused(Multiview.Refusal.SAME_LOGIN), run(same, held = held))
        assertEquals(listOf("B1"), same.released); assertTrue(held.isEmpty())
        // Another id, the same provider account (a duplicate pool entry): still tile A's login.
        val dup = FakeApi { got(PoolLogin("L9", "Copy", a.server, a.username, a.password)) }
        assertEquals(Multiview.Result.Refused(Multiview.Refusal.SAME_LOGIN), run(dup))
        assertEquals(listOf("B1"), dup.released)
    }

    // ---------------------------------------------------------------- second opinion 3: probe first, never auto-retry

    @Test fun theDecoderProbeRunsBeforeAnyLeaseSoNobodyIsBumpedForNothing() {
        val api = FakeApi { pending() }
        assertEquals(Multiview.Result.Refused(Multiview.Refusal.DECODER), run(api, probe = { false }))
        assertTrue(api.leases.isEmpty())
    }

    @Test fun busyOutsideAfterTheSettleIsGivenBackAndNeverRetried() {
        val api = FakeApi { got(b) }
        val r = run(api, check = { busy })
        assertEquals(Multiview.Result.Busy("The other login is busy outside Cats Eye."), r)
        assertEquals(1, api.leases.size)          // no second lease (the single stream tries the next login; tile B doesn't)
        assertEquals(listOf("B1"), api.released)
    }

    @Test fun theProbeTakesTileAsFormatAndCountsOnlyAHardwareDecoderThatStarts() {
        class Fake(val names: List<String>, val ok: Set<String>) : DecoderProbe.Codecs {
            val asked = ArrayList<DecoderProbe.Format>()
            override fun hardware(f: DecoderProbe.Format): List<String> { asked += f; return names }
            override fun tryStart(name: String, f: DecoderProbe.Format) = if (name == "boom") throw IllegalStateException() else name in ok
        }
        val hevc = DecoderProbe.Format("video/hevc", 1920, 1080)
        val f = Fake(listOf("boom", "nv.hevc.1", "nv.hevc.2"), setOf("nv.hevc.2"))
        assertEquals(DecoderProbe.Answer.Ok("nv.hevc.2"), DecoderProbe.probe(hevc, f))
        assertEquals(listOf(hevc), f.asked)
        assertEquals(DecoderProbe.Answer.No(listOf("nv.hevc.1")), DecoderProbe.probe(hevc, Fake(listOf("nv.hevc.1"), emptySet())))
        assertEquals(DecoderProbe.Answer.No(emptyList()), DecoderProbe.probe(hevc, Fake(emptyList(), emptySet())))
        val unknown = Fake(listOf("nv.avc"), setOf("nv.avc"))
        DecoderProbe.probe(DecoderProbe.Format("video/avc", 0, 0), unknown)
        DecoderProbe.probe(null, unknown)
        assertEquals(listOf(DecoderProbe.DEFAULT, DecoderProbe.DEFAULT), unknown.asked) // no size yet: 1080p AVC
    }

    // ---------------------------------------------------------------- pending, countdown, cancel (second opinion 8)

    @Test fun aPriorityTvWaitsWithACountdownThenPlays() {
        val api = FakeApi { pending() }
        api.claims = ArrayDeque(listOf(4 to null, 3 to null, 2 to null, null to got(b)))
        val waits = ArrayList<Int>(); val held = LinkedHashSet<String>()
        val r = run(api, waits = waits, held = held)
        assertTrue(r is Multiview.Result.Ok)
        assertEquals(listOf(4, 3, 2), waits)
        assertEquals(setOf("B1"), held)
        assertTrue(api.released.isEmpty())
    }

    @Test fun backOrOnStopWhilePendingReleasesThePendingLease() {
        val api = FakeApi { pending() }
        api.claims = ArrayDeque(List(10) { 9 to null })
        var n = 0
        val held = LinkedHashSet<String>()
        val r = run(api, alive = { n++ < 3 }, held = held)
        assertEquals(Multiview.Result.Cancelled, r)
        assertEquals(listOf("B1"), api.released)
        assertTrue(held.isEmpty())
    }

    @Test fun thePendingLeaseIsGivenUpAfterTheTtlPlus15Seconds() {
        val api = FakeApi { pending() }
        api.claims = ArrayDeque(List(1000) { 50 to null })
        val clock = Clock()
        val r = run(api, clock = clock)
        assertEquals(Multiview.Result.Busy("The other login is in use."), r)
        assertEquals(listOf("B1"), api.released)
        assertEquals(120, api.claimCount) // 60 s at the hub's 500 ms
    }

    @Test fun aHubThatDropsThePendingLeaseIsBusy() {
        val api = FakeApi { pending() }
        api.claims = ArrayDeque(listOf(null to SyncClient.LeaseResult.Busy(emptyList())))
        val held = LinkedHashSet<String>()
        assertTrue(run(api, held = held) is Multiview.Result.Busy)
        assertTrue(held.isEmpty())
    }

    // ---------------------------------------------------------------- review fixes S2, N1, N2

    @Test fun anyHubFailureIsHubDownNeverACrash() {
        for (e in listOf(HubRefused(500, "oops", "{}", signed = true), HubMoved("http://10.0.0.9", null), IllegalStateException("bad answer"), RuntimeException()))
            assertEquals(Multiview.Result.Refused(Multiview.Refusal.HUB_DOWN), run(FakeApi { throw e }))
        // A probe or provider check that throws doesn't crash either.
        assertEquals(Multiview.Result.Refused(Multiview.Refusal.DECODER), run(FakeApi { got(b) }, probe = { throw IllegalStateException() }))
        val api = FakeApi { got(b) }
        assertTrue(run(api, check = { throw java.net.SocketTimeoutException() }) is Multiview.Result.Ok) // no answer: not busy
    }

    @Test fun aRefusalWhileClaimingGivesThePendingLeaseBack() {
        val api = object : Multiview.Api {
            val released = ArrayList<String>()
            var claims = 0
            override fun lease(purpose: String, exclude: List<String>, host: String?) = pending()
            override fun claim(leaseId: String, onWait: (Int) -> Unit): SyncClient.LeaseResult? {
                claims++
                if (claims == 1) throw IOException("blip") // a network blip: keep claiming
                throw HubRefused(403, "not_allowed", "{}", signed = true)
            }
            override fun release(leaseId: String) { released += leaseId }
        }
        val held = LinkedHashSet<String>()
        assertEquals(Multiview.Result.Refused(Multiview.Refusal.HUB_DOWN), run(api, held = held))
        assertEquals(2, api.claims)
        assertEquals(listOf("B1"), api.released)
        assertTrue(held.isEmpty())
    }

    @Test fun backDuringTheSettleRecheckReleasesAtOnce() {
        val api = FakeApi { got(b, settle = 8_000) }
        var checks = 0
        var live = true
        val slept = ArrayList<Long>()
        val r = run(api, check = { checks++; if (checks == 2) live = false; busy }, alive = { live }, slept = slept)
        assertEquals(Multiview.Result.Cancelled, r)
        assertEquals(listOf("B1"), api.released)
        assertEquals(listOf(1_000L), slept) // one recheck, not the full 8 s
    }

    @Test fun tileALostWhileTileBIsAskedForCancelsTheAsk() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val calls = Calls()
        var cancelled = false
        val s = session(scope, calls) { _, onWait -> onWait(30); try { awaitCancellation() } finally { cancelled = true } }
        s.adoptA("A1", StreamSlot("tile-a"))
        s.openB { }
        withTimeout(5_000) { while (s.bState != MultiviewSession.BState.Waiting(30)) delay(5) }
        assertEquals(MultiviewSession.Collapse('A', last = true), s.onGone("A1"))
        withTimeout(5_000) { while (!cancelled) delay(5) }
        assertNull(s.a); assertNull(s.b)
        assertEquals(MultiviewSession.BState.Idle, s.bState)
        scope.cancel()
    }

    @Test fun anAskThatThrowsEndsAsFailedNotACrash() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val s = session(scope, Calls()) { _, _ -> throw IllegalStateException("boom") }
        s.adoptA("A1", StreamSlot("tile-a"))
        s.openB { }
        withTimeout(5_000) { while (s.bState !is MultiviewSession.BState.Failed) delay(5) }
        assertEquals(Multiview.Result.Refused(Multiview.Refusal.HUB_DOWN), (s.bState as MultiviewSession.BState.Failed).result)
        s.onStop(); scope.cancel()
    }

    // ---------------------------------------------------------------- 409 answers (second opinion 6)

    @Test fun busyIsOneGameAndNamesTheOtherTvNotThisOne() {
        val api = FakeApi { SyncClient.LeaseResult.Busy(listOf("Living room", "Garage Shield", "Garage Shield")) }
        val r = run(api)
        assertEquals(Multiview.Result.Busy("The other login is in use on Garage Shield."), r)
        assertEquals("The other login is in use on Garage Shield.", Multiview.message(r))
        assertEquals("The other login is in use.", Multiview.busyMessage(listOf("Living room"), "Living room"))
    }

    @Test fun deviceLimitIsItsOwnResultWithItsOwnMessage() {
        val r = run(FakeApi { SyncClient.LeaseResult.DeviceLimit })
        assertEquals(Multiview.Result.DeviceLimit, r)
        assertEquals(Multiview.DEVICE_LIMIT_MESSAGE, Multiview.message(r))
        assertNotEquals(Multiview.message(Multiview.Result.Busy(Multiview.busyMessage(emptyList(), null))), Multiview.message(r))
    }

    // ---------------------------------------------------------------- second opinion 2: settle after a handover

    @Test fun busyThenFreeWithinTheSettleIsKept() {
        val api = FakeApi { pending() }
        api.claims = ArrayDeque(listOf(null to got(b, settle = 8_000)))
        val answers = ArrayDeque(listOf(busy, busy, free))
        val slept = ArrayList<Long>()
        val r = run(api, check = { answers.removeFirst() }, slept = slept)
        assertTrue(r is Multiview.Result.Ok)
        assertTrue(api.released.isEmpty())
        assertEquals(listOf(500L, 1_000L, 1_000L), slept) // one claim wait, then two settle rechecks
        // Still busy when the settle runs out: given back, Busy.
        val api2 = FakeApi { got(b, settle = 3_000) }
        assertTrue(run(api2, check = { busy }) is Multiview.Result.Busy)
        assertEquals(listOf("B1"), api2.released)
    }

    // ---------------------------------------------------------------- the wire (SyncClient)

    private val secret = "ab".repeat(32)
    private val dc = DeviceCreds("tv-living", secret, "hubA")

    private class WireHub(val key: ByteArray) : HubTransport {
        var routes: (String, String) -> Pair<Int, String> = { _, _ -> 404 to "{}" }
        val bodies = ArrayList<Pair<String, String>>()
        override fun call(method: String, path: String, body: String, headers: Map<String, String>): HubResponse {
            bodies += path to body
            val nonce = headers["X-CE-Nonce"]!!
            val (st, json) = routes(path, nonce)
            return HubResponse(st, json, HubSig.responseSig(key, nonce, st, json.toByteArray()))
        }
    }

    @Test fun theClientReadsDeviceLimitTheCountdownAndSendsTheTileRole() {
        val h = WireHub(HubSig.deviceKey(secret))
        val c = SyncClient(RecordStore("tv-living"), h, dc)
        h.routes = { _, _ -> 409 to "{\"error\":\"device_limit\",\"limit\":2}" }
        assertEquals(SyncClient.LeaseResult.DeviceLimit, c.lease("multiview"))
        h.routes = { _, _ -> 409 to "{\"error\":\"busy\",\"holders\":[{\"device\":\"Garage\",\"purpose\":\"live\"}]}" }
        assertEquals(SyncClient.LeaseResult.Busy(listOf("Garage")), c.lease("multiview"))
        h.routes = { _, _ -> 202 to "{\"lease_id\":\"P1\",\"pending\":true,\"retry_ms\":500,\"wait_s\":4}" }
        val waits = ArrayList<Int>()
        assertNull(c.claim("P1") { waits += it })
        assertEquals(listOf(4), waits)
        h.routes = { _, _ -> 200 to "{\"ok\":true,\"ttl\":45,\"beat\":2}" }
        c.beat("L1", "multiview")
        c.beat("L1")
        val beats = h.bodies.filter { it.first == "/v1/lease/heartbeat" }.map { Json.parseObj(it.second) }
        assertEquals("multiview", beats[0]?.get("purpose"))
        assertFalse(beats[1]!!.containsKey("purpose")) // a single game sends no role, as before
    }

    @Test fun theHandoverClaimCarriesSettleMs() {
        val key = HubSig.deviceKey(secret)
        val h = WireHub(key)
        val c = SyncClient(RecordStore("tv-living"), h, dc)
        h.routes = { _, nonce ->
            val enc = Hsc1.encrypt(HubSig.payloadKey(key, nonce), "{\"id\":\"L2\",\"label\":\"KTV 2\",\"server\":\"http://ktv.example\",\"username\":\"u\",\"password\":\"p\"}".toByteArray())
            200 to "{\"lease_id\":\"P1\",\"login_id\":\"L2\",\"ttl\":45,\"beat\":2,\"settle_ms\":8000,\"login_enc\":\"$enc\"}"
        }
        assertEquals(8_000L, (c.claim("P1") as SyncClient.LeaseResult.Got).settleMs)
    }

    // ---------------------------------------------------------------- second opinion 7: persisted ids

    private class MemStore : LeaseLedger.Store {
        var ids: List<String> = emptyList(); var writes = 0
        override fun read() = ids
        override fun write(ids: List<String>) { this.ids = ids; writes++ }
    }

    @Test fun idsArePersistedOnGrantReTakeAndClaimAndClearedOnRelease() {
        val s = MemStore(); val l = LeaseLedger(s)
        l.add("A1"); l.add("B1"); l.add("B1")
        assertEquals(listOf("A1", "B1"), s.ids)
        l.replace("B1", "B2")                // the hub restarted: re-taken under a new id
        assertEquals(listOf("A1", "B2"), s.ids)
        l.remove("A1"); l.remove("nope")
        assertEquals(listOf("B2"), s.ids)
        val w = s.writes; l.remove("nope"); assertEquals(w, s.writes) // no flash write when nothing changed
        val capped = LeaseLedger(MemStore(), cap = 3).apply { (1..5).forEach { add("X$it") } }
        assertEquals(listOf("X3", "X4", "X5"), capped.ids())
    }

    @Test fun persistedIdsAreReleasedAtStartBeforeTheFirstLease() {
        val s = MemStore().apply { ids = listOf("OLD1", "OLD2") } // a crash left these
        val l = LeaseLedger(s)
        val order = ArrayList<String>()
        assertEquals(2, l.drainOnce { order += "release $it" })
        order += "lease"
        l.add("NEW1")
        assertEquals(0, l.drainOnce { order += "release $it" })    // once per process: NEW1 is this run's
        assertEquals(listOf("release OLD1", "release OLD2", "lease"), order)
        assertEquals(listOf("NEW1"), s.ids)
    }

    @Test fun aStaleIdIsReleasedHarmlesslyAndForgotten() {
        // The hub restarted (or the lease expired) since the crash: its release is a no-op or fails; either way it's gone.
        val s = MemStore().apply { ids = listOf("STALE", "GONE") }
        val l = LeaseLedger(s)
        val tried = ArrayList<String>()
        l.drainOnce { tried += it; if (it == "GONE") throw IOException("hub unreachable") }
        assertEquals(listOf("STALE", "GONE"), tried)
        assertTrue(s.ids.isEmpty())
        // The hub's answer to a stale release is 200 ok (hub test), and the next lease isn't held up by it.
        l.add("FRESH"); assertEquals(listOf("FRESH"), l.ids())
    }

    // ---------------------------------------------------------------- the two-tile session

    private class Calls {
        val released = ArrayList<String?>()
        val bound = ArrayList<Pair<String?, Boolean>>()
        val roles = ArrayList<Pair<String, String>>()
    }

    private fun session(scope: CoroutineScope, calls: Calls, acquire: suspend (String?, (Int) -> Unit) -> Multiview.Result) =
        MultiviewSession(scope, acquire, { calls.released += it }, { id, s -> calls.bound += id to (s != null) }, { id, r -> calls.roles += id to r })

    private fun ok(id: String = "B1") = Multiview.Result.Ok(Credentials("http://ktv.example", "u2", "p2"), id, "L2", "k2", "KTV 2", 45_000, 2_000, 0)

    @Test fun twoTilesThenBackToOneGameReleasesTheSlotThenTheLease() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val base = StreamSlot.heldNow()
        val calls = Calls()
        val s = session(scope, calls) { tile, onWait -> assertEquals("A1", tile); onWait(3); ok() }
        val slotA = StreamSlot("tile-a")
        s.adoptA("A1", slotA)
        val states = ArrayList<MultiviewSession.BState>()
        s.openB { states += it }
        withTimeout(5_000) { while (s.b == null) delay(5) }
        assertEquals(listOf(MultiviewSession.BState.Waiting(null), MultiviewSession.BState.Waiting(3)), states.take(2))
        assertTrue(states.last() is MultiviewSession.BState.Playing)
        assertEquals(listOf("B1" to "multiview"), calls.roles)
        assertEquals(base + 2, StreamSlot.heldNow())
        val slotB = s.b!!.slot
        s.closeB()
        assertFalse(slotB.held)
        assertEquals(listOf<String?>("B1"), calls.released)
        assertTrue(slotA.held)
        s.onStop()
        assertEquals(listOf<String?>("B1", "A1"), calls.released)
        assertEquals(base, StreamSlot.heldNow())
        scope.cancel()
    }

    @Test fun onStopWhileTileBWaitsCancelsItsAskAndReleasesBoth() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val base = StreamSlot.heldNow()
        val calls = Calls()
        var cancelled = false
        var asked = 0
        val s = session(scope, calls) { _, onWait ->
            asked++
            onWait(40)
            try { awaitCancellation() } finally { cancelled = true } // SyncManager releases the pending lease here
        }
        s.adoptA("A1", StreamSlot("tile-a"))
        s.openB { }
        withTimeout(5_000) { while (s.bState != MultiviewSession.BState.Waiting(40)) delay(5) }
        s.openB { } // a second press while it waits asks nothing new
        s.onStop()
        withTimeout(5_000) { while (!cancelled) delay(5) }
        assertEquals(1, asked)
        assertNull(s.a); assertNull(s.b)
        assertEquals(listOf<String?>("A1"), calls.released)
        assertEquals(base, StreamSlot.heldNow())
        assertEquals(MultiviewSession.BState.Idle, s.bState)
        scope.cancel()
    }

    @Test fun aRevokeCollapsesToOneGame() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val base = StreamSlot.heldNow()
        val calls = Calls()
        val s = session(scope, calls) { _, _ -> ok() }
        s.adoptA("A1", StreamSlot("tile-a"))
        s.openB { }
        withTimeout(5_000) { while (s.b == null) delay(5) }
        // Tile B taken by a priority TV: tile A stays, one game; the full Stream moved card is not shown (last = false).
        assertEquals(MultiviewSession.Collapse('B', last = false), s.onGone("B1"))
        assertNull(s.b); assertEquals("A1", s.a?.leaseId)
        assertNull(s.onGone("B1"))
        // Again, and this time tile A goes: tile B becomes the one game and says "live" on its heartbeat.
        s.openB { }
        withTimeout(5_000) { while (s.b == null) delay(5) }
        assertEquals(MultiviewSession.Collapse('A', last = false), s.onGone("A1"))
        assertEquals("B1", s.a?.leaseId); assertNull(s.b)
        assertEquals("B1" to "live", calls.roles.last())
        // The last tile goes: the full card.
        assertEquals(MultiviewSession.Collapse('A', last = true), s.onGone("B1"))
        assertEquals(base, StreamSlot.heldNow())
        assertTrue(calls.released.isEmpty()) // SyncManager released revoked leases itself (after StreamGate)
        scope.cancel()
    }

    @Test fun aFailedSecondTileIsNeverRetriedOnItsOwn() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val calls = Calls()
        var asked = 0
        val s = session(scope, calls) { _, _ -> asked++; Multiview.Result.Busy("The other login is in use on Garage.") }
        s.adoptA("A1", StreamSlot("tile-a"))
        s.openB { }
        withTimeout(5_000) { while (s.bState !is MultiviewSession.BState.Failed) delay(5) }
        delay(300)
        assertEquals(1, asked)
        assertEquals("The other login is in use on Garage.", (s.bState as MultiviewSession.BState.Failed).message)
        s.onStop()
        scope.cancel()
    }
}
