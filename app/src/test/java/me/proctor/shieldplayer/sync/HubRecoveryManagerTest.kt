package me.proctor.shieldplayer.sync

import android.content.Context
import kotlinx.coroutines.runBlocking
import me.proctor.shieldplayer.Credentials
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.net.InetAddress
import java.net.SocketTimeoutException

/** Shared bits: in-memory hubs with a made-up demo login (no provider check), addresses on a made-up home network. */
private object Hubs {
    const val SAVED = "http://192.168.1.218:8765"
    const val REAL = "http://192.168.1.36:8765"
    val own = Credentials("demo-public", "demo", "made-up")
    fun hub(id: String, seed: Byte) = HubCore(id, "Cats Eye hub", ByteArray(32) { seed }).apply {
        writeSecrets(Json.obj("logins" to listOf(mapOf("id" to "L1", "label" to "Main", "server" to "demo-public", "username" to "demo", "password" to "made-up"))))
    }
    fun transport(h: HubCore) = HubTransport { m, p, b, hd -> h.handle(m, p, hd.mapKeys { it.key.lowercase() }, b, InetAddress.getByName("192.168.1.9")) }
}

/**
 * 1.39.1 F1 and F7: SyncManager itself, end to end with in-memory hubs. The saved address goes quiet (every call times
 * out); the household hub moved to a new machine with a NEW hub id (it replaces the old one and carries this TV's key).
 * A play's lease finds it on the network, proves it, moves there, pins its new keys, and gets the lease.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class HubRecoveryManagerTest {
    @Test fun aPlayFindsTheMovedHubAndPinsItsNewKeys() = runBlocking {
        val ctx: Context = org.robolectric.RuntimeEnvironment.getApplication()
        val sync = SyncManager.get(ctx)
        val old = Hubs.hub("hubOLD", 7)
        val transports = HashMap<String, HubTransport>()
        transports[Hubs.SAVED] = Hubs.transport(old)
        sync.transportFor = { u -> transports[u] ?: HubTransport { _, _, _, _ -> throw java.net.ConnectException("no route") } }
        assertTrue("paired: ${sync.pair(Hubs.SAVED, old.currentCode(), "Living room")}", sync.mode == SyncManager.Mode.CLIENT)
        val me = sync.pairingForTest()!!
        // The hub moved: a new identity that carries this TV's key and replaces the old hub.
        val moved = Hubs.hub("hubNEW", 8)
        assertTrue(moved.importFrom(Json.obj("hub_id" to "hubOLD", "records" to emptyList<Any>()),
            mapOf("devices" to listOf(mapOf("id" to me.deviceId, "key" to Hsc1.sha256Hex(me.secret), "role" to "device")))))
        transports[Hubs.SAVED] = HubTransport { _, _, _, _ -> Thread.sleep(20); throw SocketTimeoutException("Read timed out") }
        transports[Hubs.REAL] = Hubs.transport(moved)
        sync.discovered.value = listOf(SyncManager.Found("Cats Eye hub", Hubs.REAL, "hubNEW", "hubOLD"))

        val t0 = System.currentTimeMillis()
        val a = sync.acquire(Hubs.own, "live")
        assertTrue("the play got a lease: $a", a is SyncManager.Access.Ok && a.leaseId != null)
        assertTrue("inside a bounded time", System.currentTimeMillis() - t0 < 10_000)
        assertEquals("moved to the hub that proved itself", Hubs.REAL, sync.hubUrl)
        assertEquals("pinned to the new hub's keys (F1)", moved.fingerprint, sync.hubFingerprint)
        assertEquals(moved.fingerprint, sync.pairingForTest()!!.pin!!.fingerprint)
    }
}

/** 1.39.1 F2 and F6: a slow but healthy saved address, and a hub that refuses, with nothing else on the network. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SlowHubLeaseTest {
    @Test fun aSlowAnswerIsAskedAgainAndARefusalSearchesNothing() = runBlocking {
        val ctx: Context = org.robolectric.RuntimeEnvironment.getApplication()
        val sync = SyncManager.get(ctx)
        val h = Hubs.hub("hubR", 7)
        val healthy = Hubs.transport(h)
        var slowLeases = 1
        var lateGrants = 0
        var grantedLate: String? = null
        var refuse = false
        sync.transportFor = { u ->
            if (u != Hubs.SAVED) HubTransport { _, _, _, _ -> throw java.net.ConnectException("no route") }
            else HubTransport { m, p, b, hd ->
                when {
                    refuse && p == "/v1/lease" -> HubResponse(401, Json.obj("error" to "unknown_device"))
                    p == "/v1/lease" && slowLeases > 0 -> { slowLeases--; throw SocketTimeoutException("Read timed out") }
                    // N2: the hub grants the lease, but its answer arrives after the TV stopped waiting.
                    p == "/v1/lease" && lateGrants > 0 -> { lateGrants--; grantedLate = Json.s(Json.parseObj(healthy.call(m, p, b, hd).json), "lease_id"); throw SocketTimeoutException("Read timed out") }
                    else -> healthy.call(m, p, b, hd)
                }
            }
        }
        assertTrue(sync.pair(Hubs.SAVED, h.currentCode(), "Bedroom").let { sync.mode == SyncManager.Mode.CLIENT })
        sync.discovered.value = emptyList()

        // F2: one answer too slow; no other hub on the network: the saved address proves itself again and the lease works.
        val a = sync.acquire(Hubs.own, "live")
        assertTrue("the play got a lease after one slow answer: $a", a is SyncManager.Access.Ok && a.leaseId != null)
        assertEquals(Hubs.SAVED, sync.hubUrl)
        assertEquals(0, slowLeases)
        sync.release((a as SyncManager.Access.Ok).leaseId!!)
        Thread.sleep(300)

        // N2: granted after the TV stopped waiting. The retry (same ask id) gets that same lease back: the one-login
        // household plays, instead of "in use by" this very TV.
        lateGrants = 1
        val g = sync.acquire(Hubs.own, "live")
        assertTrue("the late grant is handed back: $g", g is SyncManager.Access.Ok && g.leaseId != null)
        assertEquals(0, lateGrants)
        assertNotNull(grantedLate)
        assertEquals("the very lease the lost answer granted, not a second one", grantedLate, (g as SyncManager.Access.Ok).leaseId)
        sync.release((g as SyncManager.Access.Ok).leaseId!!)
        Thread.sleep(300)

        // F6: the hub answers and refuses: no 5 s search, an answer at once.
        refuse = true
        val t0 = System.currentTimeMillis()
        val b = sync.acquire(Hubs.own, "live")
        val took = System.currentTimeMillis() - t0
        // The login came from the hub (it leased it above), so it waits for the hub, as since 1.17 H2: Busy, said plainly.
        assertTrue("a household login waits for the hub: $b", b is SyncManager.Access.Busy)
        assertTrue("a refusal starts no search ($took ms)", took < HubRecovery.WAIT_MS)
    }
}


/** 1.39.1 negative F1: a host on the network that doesn't hold this TV's key gets nothing: no move, no new pin. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class UnprovenHubPinsNothingTest {
    @Test fun aHubWithoutTheSecretPinsNothing() = runBlocking {
        val ctx: Context = org.robolectric.RuntimeEnvironment.getApplication()
        val sync = SyncManager.get(ctx)
        val h = Hubs.hub("hubR", 7)
        val impostor = Hubs.hub("hubNEW", 9) // its own keys, and it never had this TV's
        val transports = HashMap<String, HubTransport>()
        transports[Hubs.SAVED] = Hubs.transport(h)
        sync.transportFor = { u -> transports[u] ?: HubTransport { _, _, _, _ -> throw java.net.ConnectException("no route") } }
        sync.pair(Hubs.SAVED, h.currentCode(), "Office")
        val before = sync.hubFingerprint
        assertEquals(h.fingerprint, before)
        transports[Hubs.SAVED] = HubTransport { _, _, _, _ -> throw SocketTimeoutException("Read timed out") }
        transports[Hubs.REAL] = Hubs.transport(impostor)
        sync.discovered.value = listOf(SyncManager.Found("Cats Eye hub", Hubs.REAL, "hubNEW", "hubR"))
        sync.acquire(Hubs.own, "live")
        assertEquals("never moved to it", Hubs.SAVED, sync.hubUrl)
        assertEquals("never pinned its keys", before, sync.hubFingerprint)
        assertEquals(before, sync.pairingForTest()!!.pin!!.fingerprint)
    }
}

/** A signed "moved" note for a lease, as our own retired hub sends it. */
private fun movedNote(me: DeviceCreds, to: String) = HubTransport { _, p, _, hd ->
    if (p != "/v1/lease") throw java.net.ConnectException("retired")
    val json = Json.obj("error" to "moved", "moved_to" to to, "hub_id" to "hubR")
    HubResponse(409, json, HubSig.responseSig(me.key, hd["X-CE-Nonce"]!!, 409, json.toByteArray(Charsets.UTF_8)))
}

/** 1.39.1 re-check R6: a play whose saved hub says it moved follows the note to an address that proves itself. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class FollowMoveTest {
    @Test fun aPlayFollowsTheMoveAndKeepsTheNewAddress() = runBlocking {
        val ctx: Context = org.robolectric.RuntimeEnvironment.getApplication()
        val sync = SyncManager.get(ctx)
        val h = Hubs.hub("hubR", 7)
        val transports = HashMap<String, HubTransport>()
        transports[Hubs.SAVED] = Hubs.transport(h)
        sync.transportFor = { u -> transports[u] ?: HubTransport { _, _, _, _ -> throw java.net.ConnectException("no route") } }
        sync.pair(Hubs.SAVED, h.currentCode(), "Living room")
        transports[Hubs.SAVED] = movedNote(sync.pairingForTest()!!, Hubs.REAL)
        transports[Hubs.REAL] = Hubs.transport(h) // the same hub, at its new address
        val a = sync.acquire(Hubs.own, "live")
        assertTrue("played after following the move: $a", a is SyncManager.Access.Ok && a.leaseId != null)
        assertEquals(Hubs.REAL, sync.hubUrl)
        assertEquals(Hubs.REAL, ctx.getSharedPreferences("sync", Context.MODE_PRIVATE).getString("last_hub_url", null))
    }
}

/** Re-check R6: a note pointing at an address that can't prove it holds this TV's key is not followed. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class UnprovenMoveTest {
    @Test fun aMoveToAnUnprovenAddressIsNotFollowed() = runBlocking {
        val ctx: Context = org.robolectric.RuntimeEnvironment.getApplication()
        val sync = SyncManager.get(ctx)
        val h = Hubs.hub("hubR", 7)
        val transports = HashMap<String, HubTransport>()
        transports[Hubs.SAVED] = Hubs.transport(h)
        sync.transportFor = { u -> transports[u] ?: HubTransport { _, _, _, _ -> throw java.net.ConnectException("no route") } }
        sync.pair(Hubs.SAVED, h.currentCode(), "Office")
        val pin = sync.hubFingerprint
        transports[Hubs.SAVED] = movedNote(sync.pairingForTest()!!, Hubs.REAL)
        transports[Hubs.REAL] = Hubs.transport(Hubs.hub("hubX", 9)) // never had this TV's key
        val a = sync.acquire(Hubs.own, "live")
        assertTrue("no lease from an unproven address: $a", a !is SyncManager.Access.Ok || a.leaseId == null)
        assertEquals("not followed", Hubs.SAVED, sync.hubUrl)
        assertEquals("no new pin", pin, sync.hubFingerprint)
    }
}

/** Re-check R6: Leave hub while a search is running: the search's result writes nothing. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class LeaveDuringRecoveryTest {
    @Test fun leavingDuringASearchWritesNothing() {
        val ctx: Context = org.robolectric.RuntimeEnvironment.getApplication()
        val sync = SyncManager.get(ctx)
        val h = Hubs.hub("hubR", 7)
        val transports = HashMap<String, HubTransport>()
        transports[Hubs.SAVED] = Hubs.transport(h)
        sync.transportFor = { u -> transports[u] ?: HubTransport { _, _, _, _ -> throw java.net.ConnectException("no route") } }
        sync.pair(Hubs.SAVED, h.currentCode(), "Bedroom")
        val proving = java.util.concurrent.CountDownLatch(1)
        val left = java.util.concurrent.CountDownLatch(1)
        val real = Hubs.transport(h)
        transports[Hubs.SAVED] = HubTransport { _, _, _, _ -> throw SocketTimeoutException("Read timed out") }
        // The found hub's proof waits until the TV has left the hub.
        transports[Hubs.REAL] = HubTransport { m, p, b, hd -> if (p == "/v1/prove") { proving.countDown(); left.await(5, java.util.concurrent.TimeUnit.SECONDS) }; real.call(m, p, b, hd) }
        sync.discovered.value = listOf(SyncManager.Found("Cats Eye hub", Hubs.REAL, "hubR", null))
        var result: SyncManager.Recovery? = null
        val t = Thread { result = sync.recoverHub() }.apply { start() }
        assertTrue(proving.await(5, java.util.concurrent.TimeUnit.SECONDS))
        sync.leaveHub()
        left.countDown()
        t.join(10_000)
        assertEquals(SyncManager.Recovery.NONE, result)
        assertEquals(SyncManager.Mode.NONE, sync.mode)
        assertEquals("no pairing written back", null, sync.pairingForTest())
        assertTrue("no hub address written back: ${sync.hubUrl}", sync.hubUrl != Hubs.REAL)
    }
}
