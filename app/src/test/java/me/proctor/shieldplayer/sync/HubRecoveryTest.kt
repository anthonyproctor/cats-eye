package me.proctor.shieldplayer.sync

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.net.SocketTimeoutException

/**
 * 1.39 (living room, 12/18): the saved hub address accepted connections and never answered (a jammed forwarder), so
 * every play failed. A lease that times out now finds the hub again on the network and asks once more there; an
 * address is used only after it proves it holds this TV's key. Made-up logins, in-memory hubs, no network.
 */
class HubRecoveryTest {
    private val saved = "http://192.168.1.218:8765"
    private val real = "http://192.168.1.36:8765"
    private val rogue = "http://192.168.1.77:8765"

    private fun hub(id: String, seed: Byte) = HubCore(id, "Cats Eye hub", ByteArray(32) { seed }).apply {
        writeSecrets(Json.obj("logins" to listOf(mapOf("id" to "L1", "label" to "Main", "server" to "http://iptv.invalid", "username" to "made-up", "password" to "made-up-pass"))))
    }
    private fun transport(h: HubCore) = HubTransport { m, p, b, hd -> h.handle(m, p, hd.mapKeys { it.key.lowercase() }, b, InetAddress.getByName("192.168.1.9")) }
    /** An address that takes the request and never answers: the read times out. */
    private val jammed = HubTransport { _, _, _, _ -> Thread.sleep(50); throw SocketTimeoutException("Read timed out") }

    @Test fun aLeaseThatTimesOutFindsTheHubAgainAndSucceeds() {
        val h = hub("hubR", 7)
        val paired = SyncClient(RecordStore("tvr"), transport(h), null).apply { pair(h.currentCode(), "Living room") }
        val creds = paired.creds!!
        val transports = mapOf(saved to jammed, real to transport(h))
        val store = RecordStore("tvr2")
        val t0 = System.currentTimeMillis()
        var url = saved
        val first = runCatching { SyncClient(store, transports.getValue(url), creds).lease("live") }
        assertTrue("the saved address times out", first.exceptionOrNull() is java.io.IOException)
        val found = listOf(SyncManager.Found("Cats Eye hub", real, h.hubId, null))
        val moved = HubRecovery.find(url, { found }, h.hubId, prove = { u -> runCatching { SyncClient(store, transports.getValue(u), creds).prove() }.isSuccess })
        assertEquals("the hub that proved itself", real, moved)
        url = moved!!
        val r = SyncClient(store, transports.getValue(url), creds).lease("live")
        assertTrue("the lease works after one repoint: $r", r is SyncClient.LeaseResult.Got)
        assertTrue("inside a bounded time", System.currentTimeMillis() - t0 < 5_000)
    }

    @Test fun anAddressThatDoesntProveIsNeverUsed() {
        val h = hub("hubR", 7)
        val other = hub("hubX", 9) // another hub, its own keys: it can't sign for this TV's pairing
        val creds = SyncClient(RecordStore("tvr"), transport(h), null).apply { pair(h.currentCode(), "Living room") }.creds!!
        val transports = mapOf(rogue to transport(other), saved to jammed)
        var clock = 0L
        val proved = mutableListOf<String>()
        val moved = HubRecovery.find(saved, { listOf(SyncManager.Found("Cats Eye hub", rogue, h.hubId, null)) }, h.hubId,
            prove = { u -> runCatching { SyncClient(RecordStore("tvr3"), transports.getValue(u), creds).prove() }.isSuccess.also { if (it) proved += u } },
            sleep = { clock += it }, now = { clock })
        assertNull("a hub that can't prove it holds this TV's key gets nothing", moved)
        assertTrue(proved.isEmpty())
        assertTrue("gave up after the wait", clock >= HubRecovery.WAIT_MS)
    }

    @Test fun onlyHomeNetworkAddressesAndNeverTheSavedOne() {
        var asked = mutableListOf<String>()
        HubRecovery.find(saved, { listOf(SyncManager.Found("a", saved, null, null), SyncManager.Found("b", "http://203.0.113.9:8765", null, null)) }, null,
            prove = { asked += it; true }, waitMs = 0)
        assertTrue("never the saved address or a public one: $asked", asked.isEmpty())
    }

    @Test fun quickCallsGiveUpFast() {
        assertEquals("the lease a play waits on: 8 s to read (1.39.1 F2)", HttpTransport.QUICK_CONNECT_MS to HttpTransport.LEASE_READ_MS, HttpTransport.timeoutsFor("/v1/lease"))
        assertEquals(HttpTransport.QUICK_CONNECT_MS to HttpTransport.QUICK_READ_MS, HttpTransport.timeoutsFor("/v1/hello"))
        assertEquals(HttpTransport.QUICK_CONNECT_MS to HttpTransport.QUICK_READ_MS, HttpTransport.timeoutsFor("/v1/prove"))
        assertEquals("long transfers keep their time", 5_000 to 15_000, HttpTransport.timeoutsFor("/v1/sync"))
        assertEquals(5_000 to 15_000, HttpTransport.timeoutsFor("/v1/leases"))
        for (p in listOf("/v1/lease/heartbeat", "/v1/lease/claim", "/v1/lease/release")) assertEquals("1.39.1 F4: $p", 5_000 to 15_000, HttpTransport.timeoutsFor(p))
        // A real socket that accepts and never answers: prove gives up in about 4 s, the lease in about 8 s, not 15.
        java.net.ServerSocket(0, 50, InetAddress.getLoopbackAddress()).use { ss ->
            val keep = Thread { runCatching { while (true) ss.accept() } }.apply { isDaemon = true; start() }
            val t0 = System.currentTimeMillis()
            val e = runCatching { HttpTransport("http://127.0.0.1:${ss.localPort}").call("GET", "/v1/prove", "", emptyMap()) }.exceptionOrNull()
            val took = System.currentTimeMillis() - t0
            assertTrue("timed out: $e", e is java.io.IOException)
            assertTrue("gave up in $took ms", took in 3_000..6_500)
            keep.interrupt()
        }
    }

    @Test fun aListOfDeadHubsCantHoldAPlayForLong() { // 1.39.1 F3
        var clock = 0L
        val tried = mutableListOf<String>()
        val dead = (1..10).map { SyncManager.Found("Cats Eye hub", "http://192.168.1.${100 + it}:8765", null, null) }
        val moved = HubRecovery.find(saved, { dead }, null, prove = { u -> tried += u; clock += 7_500; false },
            sleep = { clock += it }, now = { clock })
        assertNull(moved)
        assertTrue("the deadline is checked before each try: ${tried.size} tries, $clock ms", tried.size == 1 && clock <= HubRecovery.WAIT_MS + 7_500)
        // With a long deadline, the cap is what stops it (1.39.1 review).
        clock = 0L; tried.clear()
        assertNull(HubRecovery.find(saved, { dead }, null, prove = { u -> tried += u; clock += 7_500; false },
            waitMs = 600_000, sleep = { clock += it }, now = { clock }))
        assertEquals("at most ${HubRecovery.MAX_TRIES} tried", HubRecovery.MAX_TRIES, tried.size)
    }

    @Test fun signInSaysWhatTheHubDid() { // 1.39.1 N1, F6: Moved, Untrusted, Refused 401 and 429, and no answer
        val creds = DeviceCreds("dev1", "made-up-secret", "hubR")
        fun signIn(t: HubTransport) = HubSignIn.signIn(SyncClient(RecordStore("tvs"), t, creds))
        assertEquals(HubSignIn.Result.Unreachable, signIn { _, _, _, _ -> throw java.net.ConnectException("refused") })
        assertEquals(HubSignIn.Result.Unreachable, signIn { _, _, _, _ -> throw SocketTimeoutException("Read timed out") })
        assertEquals("an answer that isn't signed by our hub", HubSignIn.Result.Unreachable,
            signIn { _, _, _, _ -> HubResponse(200, Json.obj("lease_id" to "x"), "not-a-signature") })
        assertEquals(HubSignIn.Result.Refused, signIn { _, _, _, _ -> HubResponse(401, Json.obj("error" to "unknown_device")) })
        assertEquals(HubSignIn.Result.Refused, signIn { _, _, _, _ -> HubResponse(429, Json.obj("error" to "slow_down")) })
        // Our own retired hub's signed forwarding note: a move, not a refusal.
        val moved = signIn { _, _, _, hd ->
            val json = Json.obj("error" to "moved", "moved_to" to "http://192.168.1.36:8765", "hub_id" to "hubNEW")
            HubResponse(409, json, HubSig.responseSig(creds.key, hd["X-CE-Nonce"]!!, 409, json.toByteArray(Charsets.UTF_8)))
        }
        assertEquals(HubSignIn.Result.Moved("http://192.168.1.36:8765"), moved)
    }
}
