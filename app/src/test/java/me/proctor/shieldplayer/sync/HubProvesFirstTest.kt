package me.proctor.shieldplayer.sync

import android.content.Context
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.net.InetAddress

/**
 * 1.50: away from home, some other device can sit at the hub's old address. It must not be sent what this TV watches: the
 * hub proves itself first after a network change or a failed contact. At home nothing is asked twice.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class HubProvesFirstTest {
    private val url = "http://192.168.1.80:8765"
    private val title = "Made-up Movie Night"

    @Test fun anotherDeviceAtTheHubsAddressIsNeverSentATitle() {
        val ctx: Context = org.robolectric.RuntimeEnvironment.getApplication()
        val sync = SyncManager.get(ctx)
        val hub = HubCore("hubP", "Cats Eye hub", ByteArray(32) { 7 })
        val sent = java.util.Collections.synchronizedList(ArrayList<Pair<String, String>>()) // path, body
        val home = HubTransport { m, p, b, h -> sent += p to b; hub.handle(m, p, h.mapKeys { it.key.lowercase() }, b, InetAddress.getByName("192.168.1.9")) }
        // Not our hub: it answers everything, and can't sign.
        val stranger = HubTransport { _, p, b, _ -> sent += p to b; HubResponse(200, "{}") }
        val gone = HubTransport { _, p, b, _ -> sent += p to b; throw java.net.ConnectException("no route") }
        var at = home
        sync.transportFor = { HubTransport { m, p, b, h -> at.call(m, p, b, h) } }
        sync.lanAddressFor = { InetAddress.getByName("192.168.1.50") }
        sync.pair(url, hub.currentCode(), "Living room")
        assertEquals(SyncManager.Mode.CLIENT, sync.mode)

        // At home: no proof is asked for between good syncs, however many there are.
        assertTrue(syncs(sync)); sent.clear()
        repeat(3) { sync.store.put("p/x/fav/$it", "home $it"); assertTrue(syncs(sync)) }
        sync.reportStatus("Player", title, "Sam", "1.50.0")
        assertEquals("at home nothing more is asked: ${sent.map { it.first }}", 0, sent.count { it.first == "/v1/prove" })
        assertTrue(sent.any { title in it.second })

        // Another network, and something else at that address.
        at = stranger; sync.lanAddressFor = { InetAddress.getByName("10.0.0.23") }; sent.clear()
        sync.store.put("p/x/fav/away", title)
        assertFalse(syncs(sync))
        sync.reportStatus("Player", "$title 2", "Sam", "1.50.0")
        assertTrue("it was asked to prove itself", sent.isNotEmpty() && sent.all { it.first == "/v1/prove" })
        assertFalse("nothing watched here was sent: $sent", sent.any { title in it.second })

        // The same network, after the hub went quiet once: the same rule.
        at = home; sync.lanAddressFor = { InetAddress.getByName("192.168.1.50") }
        assertTrue(syncs(sync))
        at = gone; sync.store.put("p/x/fav/quiet", "$title 3"); syncs(sync)
        at = stranger; sent.clear()
        syncs(sync); sync.reportStatus("Player", "$title 4", "Sam", "1.50.0")
        assertFalse("nothing after a failed contact: $sent", sent.any { title in it.second })

        // The real hub again: it proves itself and gets everything that waited.
        at = home; sent.clear()
        assertTrue(syncs(sync))
        assertEquals("/v1/prove", sent.first().first)
        assertTrue(sent.any { it.first == "/v1/sync" && "$title 3" in it.second })
    }

    /** One sync of our own (the store's own delayed sync may be running). */
    private fun syncs(s: SyncManager): Boolean {
        val until = System.currentTimeMillis() + 10_000
        while (s.syncRunning && System.currentTimeMillis() < until) Thread.sleep(20)
        return s.syncNow()
    }
}

/** 1.50: after a contact failed, whatever answers at the hub's address is sent no title until it has proved itself. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class NoTitleAfterAFailedContactTest {
    @Test fun aStrangerAtTheHubsAddressGetsNothing() {
        val sync = SyncManager.get(org.robolectric.RuntimeEnvironment.getApplication())
        val hub = HubCore("hubF", "Cats Eye hub", ByteArray(32) { 7 })
        val got = java.util.Collections.synchronizedList(ArrayList<String>())
        var at = HubTransport { m, p, b, h -> hub.handle(m, p, h.mapKeys { it.key.lowercase() }, b, InetAddress.getByName("192.168.1.9")) }
        sync.transportFor = { HubTransport { m, p, b, h -> at.call(m, p, b, h) } }
        sync.pair("http://192.168.1.80:8765", hub.currentCode(), "Living room")
        fun syncs() { val end = System.currentTimeMillis() + 10_000; while (sync.syncRunning && System.currentTimeMillis() < end) Thread.sleep(20); sync.syncNow() }
        syncs()
        at = HubTransport { _, _, _, _ -> throw java.net.ConnectException("no route") }
        sync.store.put("p/x/fav/1", "Made-up Movie Night"); syncs()
        at = HubTransport { _, p, b, _ -> got += "$p $b"; HubResponse(200, "{}") }
        syncs(); sync.reportStatus("Player", "Made-up Movie Night", "Sam", "1.50.0")
        assertTrue(got.isNotEmpty())
        assertFalse("sent to a stranger: $got", got.any { "Made-up Movie Night" in it })
    }
}
