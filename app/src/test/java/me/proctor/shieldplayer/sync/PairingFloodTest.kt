package me.proctor.shieldplayer.sync

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress

/** 1.38 review M1 on the built-in hub: a host that starts pairing runs and never finishes them can't jam pairing. */
class PairingFloodTest {
    private class Clock(var t: Long = 1_800_000_000_000L) { fun now() = t }
    private val c = Clock()
    private val hub = HubCore("hubF", "Hub TV", ByteArray(32) { 5 }, c::now)

    private fun start(ip: String): Int {
        val sid = java.util.UUID.randomUUID().toString().replace("-", "")
        val a = PairingV3.Run("00000000", "pair", sid).publicHex
        return hub.handle("POST", "/v1/pair/start", emptyMap(), Json.obj("sid" to sid, "a" to a), InetAddress.getByName(ip)).status
    }
    private fun flood(ips: List<String>, minutes: Int) = repeat(minutes * 5) { ips.forEach { start(it) }; c.t += 12_000 }
    private fun realTv(code: String) = runCatching {
        SyncClient(RecordStore("real", c::now), HubTransport { m, p, b, hd -> hub.handle(m, p, hd.mapKeys { it.key.lowercase() }, b, InetAddress.getByName("192.168.1.5")) }, null, c::now)
            .pair(code, "Real TV")
    }.isSuccess

    @Test fun oneAddressHoldsAtMostTwoRuns() {
        hub.newCode()
        assertEquals(listOf(200, 200, 429), List(3) { start("192.168.9.9") })
        assertEquals(200, start("192.168.9.10"))
    }

    @Test fun aRealTvPairsWhileOneAddressFloods() {
        val code = hub.newCode()
        flood(listOf("192.168.9.9"), 7)
        assertFalse(hub.pairingClosed)
        assertTrue(realTv(code))
    }

    @Test fun aRealTvPairsWhileTwoAddressesFloodRightAfterANewCode() {
        flood(listOf("192.168.9.9", "fd00::9"), 3)
        val code = hub.newCode()
        flood(listOf("192.168.9.9", "fd00::9"), 1)
        assertTrue(realTv(code))
    }

    @Test fun aWideFloodClosesPairingVisiblyAndANewCodeReopensIt() {
        hub.newCode()
        val ips = (10 until 20).map { "192.168.8.$it" }
        repeat(3) { ips.forEach { start(it); start(it) }; c.t += HubCore.PAIR_TTL + 1 }
        start("192.168.8.99")
        assertTrue(hub.pairingClosed)
        assertEquals(423, start("192.168.1.5"))
        assertTrue(realTv(hub.newCode()))
    }
}
