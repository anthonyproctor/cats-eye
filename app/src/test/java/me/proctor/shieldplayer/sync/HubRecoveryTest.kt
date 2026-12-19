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
        assertEquals(HttpTransport.QUICK_CONNECT_MS to HttpTransport.QUICK_READ_MS, HttpTransport.timeoutsFor("/v1/lease"))
        assertEquals(HttpTransport.QUICK_CONNECT_MS to HttpTransport.QUICK_READ_MS, HttpTransport.timeoutsFor("/v1/hello"))
        assertEquals(HttpTransport.QUICK_CONNECT_MS to HttpTransport.QUICK_READ_MS, HttpTransport.timeoutsFor("/v1/prove"))
        assertEquals("long transfers keep their time", 5_000 to 15_000, HttpTransport.timeoutsFor("/v1/sync"))
        assertEquals(5_000 to 15_000, HttpTransport.timeoutsFor("/v1/leases"))
        // A real socket that accepts and never answers: the lease call gives up in about 4 s, not 15.
        java.net.ServerSocket(0, 50, InetAddress.getLoopbackAddress()).use { ss ->
            val keep = Thread { runCatching { while (true) ss.accept() } }.apply { isDaemon = true; start() }
            val t0 = System.currentTimeMillis()
            val e = runCatching { HttpTransport("http://127.0.0.1:${ss.localPort}").call("POST", "/v1/lease", "{}", emptyMap()) }.exceptionOrNull()
            val took = System.currentTimeMillis() - t0
            assertTrue("timed out: $e", e is java.io.IOException)
            assertTrue("gave up in $took ms", took in 3_000..6_500)
            keep.interrupt()
        }
    }
}
