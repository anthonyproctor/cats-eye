package me.proctor.shieldplayer.sync

import me.proctor.shieldplayer.StreamSlot
import me.proctor.shieldplayer.ui.StreamWords
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 1.17 stream priority, the TV side: a signed "revoked" heartbeat, the pending lease and its claim, and the stop
 * order on revoke (StreamGate first, the hub's release after). The hub side is hub/test_catseye_hub.py
 * StreamPriorityTest (preemption rules, the PIN gate, the no-double-use property test).
 */
class StreamPriorityTest {
    private val secret = "ab".repeat(32)
    private val creds = DeviceCreds("tv-garage", secret, "hubA")

    /** A stand-in for a 1.17 Pi hub, answering a few routes with signed replies (as catseye_hub.py does). */
    private class FakeHub(val key: ByteArray) : HubTransport {
        var routes: (String, String) -> Pair<Int, String> = { _, _ -> 404 to "{\"error\":\"not_found\"}" }
        var sign = true
        val calls = ArrayList<String>()
        override fun call(method: String, path: String, body: String, headers: Map<String, String>): HubResponse {
            calls += path
            val nonce = headers["X-CE-Nonce"]!!
            val (st, json) = routes(path, nonce)
            return HubResponse(st, json, if (sign) HubSig.responseSig(key, nonce, st, json.toByteArray()) else null)
        }
    }

    private fun client(h: FakeHub) = SyncClient(RecordStore("tv-garage"), h, creds)

    @Test fun aSignedRevokeSaysWhoTookTheStream() {
        val h = FakeHub(HubSig.deviceKey(secret))
        h.routes = { p, _ -> if (p == "/v1/lease/heartbeat") 410 to "{\"error\":\"revoked\",\"revoked\":{\"by\":\"Living room\"}}" else 404 to "{}" }
        assertEquals(SyncClient.Beat.Revoked("Living room"), client(h).beat("L1"))
        assertFalse(client(h).heartbeat("L1"))
        h.routes = { _, _ -> 410 to "{\"error\":\"lease_gone\"}" }
        assertEquals(SyncClient.Beat.Gone, client(h).beat("L1"))
        h.routes = { _, _ -> 200 to "{\"ok\":true,\"ttl\":45,\"beat\":2}" }
        assertEquals(SyncClient.Beat.Renewed(2_000), client(h).beat("L1"))
        h.routes = { _, _ -> 200 to "{\"ok\":true,\"ttl\":45}" } // a hub with no beat: the old 15 s
        assertEquals(SyncClient.Beat.Renewed(15_000), client(h).beat("L1"))
    }

    @Test fun nobodyButTheHubCanSendARevoke() {
        // An unsigned (or wrongly signed) "revoked" from someone on the LAN is never taken as a revoke.
        val h = FakeHub(HubSig.deviceKey(secret)).apply { sign = false }
        h.routes = { _, _ -> 410 to "{\"error\":\"revoked\",\"revoked\":{\"by\":\"Attacker\"}}" }
        assertThrows(HubUntrusted::class.java) { client(h).beat("L1") }
        val wrong = FakeHub(HubSig.deviceKey("cd".repeat(32)))
        wrong.routes = h.routes
        assertThrows(HubUntrusted::class.java) { client(wrong).beat("L1") }
    }

    @Test fun anUnsigned401SayingRevokedIsNotARevoke() {
        // Final check 1.17 H5: refusals (401, 429) travel unsigned, so one can't stop a stream as "moved to another TV".
        val h = FakeHub(HubSig.deviceKey(secret)).apply { sign = false }
        for (st in listOf(401, 429)) {
            h.routes = { _, _ -> st to "{\"error\":\"revoked\",\"revoked\":{\"by\":\"Attacker\"}}" }
            // 1.18 (recheck N2): nor is it "gone": it's "couldn't tell" (IOException), so the stream keeps playing.
            val b = runCatching { client(h).beat("L1") }
            assertTrue("unsigned $st must be 'couldn't tell', got $b", b.exceptionOrNull() is java.io.IOException)
        }
        // An unsigned "lease gone" doesn't stop a stream either.
        h.routes = { _, _ -> 401 to "{\"error\":\"lease_gone\"}" }
        assertTrue(runCatching { client(h).beat("L1") }.exceptionOrNull() is java.io.IOException)
        // A signed answer that isn't a 410 doesn't revoke either.
        val s = FakeHub(HubSig.deviceKey(secret))
        s.routes = { _, _ -> 403 to "{\"error\":\"revoked\",\"revoked\":{\"by\":\"Odd\"}}" }
        assertFalse(client(s).beat("L1") is SyncClient.Beat.Revoked)
        // Only the hub's signed 410 does.
        s.routes = { _, _ -> 410 to "{\"error\":\"revoked\",\"revoked\":{\"by\":\"Living room\"}}" }
        assertEquals(SyncClient.Beat.Revoked("Living room"), client(s).beat("L1"))
    }

    @Test fun onlyASignedRefusalSaysTheLeaseIsGone() {
        // 1.18 (recheck N2): the hub's own signed 410 lease_gone (or any signed refusal) is "gone".
        val s = FakeHub(HubSig.deviceKey(secret))
        s.routes = { _, _ -> 410 to "{\"error\":\"lease_gone\"}" }
        assertEquals(SyncClient.Beat.Gone, client(s).beat("L1"))
    }

    @Test fun theLeaseDeadlineRunsFromTheSend() {
        // 1.18 (recheck N6): a heartbeat sent at t=1000 whose answer took 12 s still ends at 1000 + ttl, not 13000 + ttl.
        assertEquals(46_000L, LeaseClock.deadline(1_000L, 45_000L))
    }

    @Test fun aPriorityTvWaitsForTheHandoverThenGetsTheLogin() {
        val key = HubSig.deviceKey(secret)
        val h = FakeHub(key)
        var ready = false
        h.routes = { p, nonce ->
            when (p) {
                "/v1/lease" -> 202 to "{\"lease_id\":\"P1\",\"login_id\":\"L2\",\"ttl\":45,\"beat\":2,\"pending\":true,\"retry_ms\":500}"
                "/v1/lease/claim" -> if (!ready) 202 to "{\"lease_id\":\"P1\",\"pending\":true,\"retry_ms\":500}" else {
                    val enc = Hsc1.encrypt(HubSig.payloadKey(key, nonce), "{\"id\":\"L2\",\"label\":\"KTV 2\",\"server\":\"http://ktv.example\",\"username\":\"u\",\"password\":\"p\"}".toByteArray())
                    200 to "{\"lease_id\":\"P1\",\"login_id\":\"L2\",\"ttl\":45,\"beat\":2,\"login_enc\":\"$enc\"}"
                }
                else -> 404 to "{}"
            }
        }
        val c = client(h)
        val p = c.lease("live", host = "ktv.example") as SyncClient.LeaseResult.Pending
        assertEquals("P1", p.leaseId); assertEquals(500, p.retryMs); assertEquals(2_000, p.beatMs)
        assertNull(c.claim("P1"))
        ready = true
        val got = c.claim("P1") as SyncClient.LeaseResult.Got
        assertEquals("L2", got.login.id); assertEquals(2_000, got.beatMs)
        h.routes = { _, _ -> 410 to "{\"error\":\"lease_gone\"}" }
        assertTrue(c.claim("P1") is SyncClient.LeaseResult.Busy)
    }

    @Test fun onRevokeTheStreamStopsBeforeTheHubHearsReleased() {
        val slot = StreamSlot("live")
        val player = Any()
        slot.enter(player) // the player has a provider connection open on the slot
        val order = ArrayList<String>()
        val closer = Thread { Thread.sleep(150); order += "closed"; slot.exit(player) } // the player stops on the revoke
        closer.start()
        Revocation.stopThenRelease(slot) { order += "released (slot held=${slot.held}, open=${slot.openCount()})" }
        closer.join()
        assertEquals(listOf("closed", "released (slot held=false, open=0)"), order)
        assertThrows(StreamSlot.Refused::class.java) { slot.enter(Any()) } // nothing can open on it again
        // A slot whose player never closes is given back after the wait anyway (the hub must hear eventually).
        val stuck = StreamSlot("vod").apply { enter(player) }
        val t0 = System.currentTimeMillis()
        var released = false
        Revocation.stopThenRelease(stuck, waitMs = 200) { released = true }
        assertTrue(released && System.currentTimeMillis() - t0 >= 200)
        assertFalse(stuck.held)
        Revocation.stopThenRelease(null) { order += "no slot" }
        assertEquals("no slot", order.last())
    }

    @Test fun wordsHoldForAnyPoolAndShowLabelsOnly() {
        assertEquals("The stream is in use.", StreamWords.allInUse(1))
        assertEquals("Both streams are in use.", StreamWords.allInUse(2))
        assertEquals("All 3 streams are in use.", StreamWords.allInUse(3))
        assertEquals("Den TV is using KTV viewer2", StreamWords.use(SyncClient.StreamUse("Den TV", "KTV viewer2", false)))
        assertEquals("This TV is using Main", StreamWords.use(SyncClient.StreamUse("Living room", "Main", true)))
        assertEquals("ktv.example", LeasePolicy.hostOf("http://KTV.example:8080/path"))
        assertNull(LeasePolicy.hostOf("not a url"))
        assertEquals("That's not the household admin PIN.", LeasePolicy.pinMessage("wrong_pin"))
        // Only the admin sets or changes the PIN (release lead, 1.17): a TV is told so, never offered a way.
        assertTrue(LeasePolicy.pinMessage("pin_admin_only").contains("catseye settings admin-pin"))
        assertTrue(LeasePolicy.pinMessage("no_pin_set").contains("catseye settings admin-pin"))
    }

    @Test fun streamsViewParsesLabelsAndHostsOnly() {
        val h = FakeHub(HubSig.deviceKey(secret))
        h.routes = { p, _ -> if (p == "/v1/streams") 200 to ("{\"home_login\":\"L1\",\"priority\":false,\"priority_tv_exists\":true,\"pin_set\":true,\"pin_locked\":false," +
            "\"logins\":[{\"id\":\"L1\",\"label\":\"KTV 1\",\"host\":\"ktv.example\"},{\"id\":\"L2\",\"label\":\"Mom's service\",\"host\":\"other.example\"}]," +
            "\"streams\":[{\"device\":\"Garage\",\"login\":\"KTV 1\",\"this_tv\":false}]}") else 404 to "{\"error\":\"not_found\"}" }
        val v = client(h).streams()!!
        assertEquals("L1", v.homeLogin); assertTrue(v.priorityTvExists); assertTrue(v.pinSet)
        assertEquals(listOf("KTV 1", "Mom's service"), v.logins.map { it.label })
        assertEquals(listOf("ktv.example", "other.example"), v.logins.map { it.host })
        assertEquals("Garage is using KTV 1", StreamWords.use(v.uses.single()))
        h.routes = { _, _ -> 404 to "{\"error\":\"not_found\"}" } // the built-in hub: no priority there
        assertNull(client(h).streams())
    }
}
