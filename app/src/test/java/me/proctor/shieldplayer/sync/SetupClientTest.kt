package me.proctor.shieldplayer.sync

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress

/** 1.38 client side of household setup: create_pin, tv_code (encrypted), self-rename, setup_until. */
class SetupClientTest {
    private class Clock(var t: Long = 1_800_000_000_000L) { fun now() = t }
    private val lan = InetAddress.getByName("192.168.1.20")

    /** Real creds from the built-in hub, then a fake Pi hub that signs its answers with the device key. */
    private fun client(answer: (path: String, nonce: String, key: ByteArray) -> Pair<Int, String>): Pair<SyncClient, MutableList<String>> {
        val c = Clock()
        val h = HubCore("hubA", "Hub", ByteArray(32) { it.toByte() }, c::now)
        val paired = SyncClient(RecordStore("d", c::now), HubTransport { m, p, b, hd -> h.handle(m, p, hd.mapKeys { it.key.lowercase() }, b, lan) }, null, c::now)
        paired.pair(h.currentCode(), "TV")
        val creds = paired.creds!!
        val bodies = mutableListOf<String>()
        val fake = HubTransport { _, p, b, hd ->
            bodies += b
            val nonce = hd["X-CE-Nonce"]!!
            val (st, json) = answer(p, nonce, creds.key)
            HubResponse(st, json, HubSig.responseSig(creds.key, nonce, st, json.toByteArray()))
        }
        return SyncClient(RecordStore("d2", c::now), fake, creds, c::now) to bodies
    }

    @Test fun tvCodeComesBackEncryptedAndIsChecked() {
        val (c, bodies) = client { _, n, k -> 200 to Json.obj("ok" to true, "code_enc" to Hsc1.encrypt(HubSig.payloadKey(k, n),
            Json.obj("code" to "12345678", "expires" to 99L, "fingerprint" to "ab12").toByteArray())) }
        val (code, err) = c.tvCode("2468")
        assertNull(err)
        assertEquals(SyncClient.TvCode("12345678", 99L, "ab12"), code)
        assertFalse(bodies.single().contains("2468"))              // the PIN travels sealed
    }

    @Test fun aPlainOrBrokenTvCodeAnswerIsRefused() {
        val (c, _) = client { _, _, _ -> 200 to Json.obj("ok" to true, "code" to "12345678") }
        assertTrue(runCatching { c.tvCode("2468") }.exceptionOrNull() is HubUntrusted)
    }

    @Test fun hubErrorsBecomePlainWords() {
        for (code in listOf("setup_expired", "pin_exists", "code_busy", "pin_admin_only", "wrong_pin", "pin_locked")) {
            val (c, _) = client { _, _, _ -> 403 to Json.obj("error" to code) }
            assertEquals(code, c.createPin("2468"))
            assertFalse(LeasePolicy.pinMessage(code).contains(code))  // no raw code reaches the screen
        }
    }

    @Test fun saveNameAgainstAHubWithoutTheRouteIsPlainWords() { // 1.38 review L2
        val (c, _) = client { _, _, _ -> 404 to Json.obj("error" to "not_found") }
        assertEquals("not_found", c.renameSelf("Den"))
        assertEquals(LeasePolicy.RENAME_UNSUPPORTED, LeasePolicy.renameMessage("not_found"))
        for (code in listOf("not_found", "name_taken", "made_up_code", "refused"))
            assertFalse(code, LeasePolicy.renameMessage(code).contains(code))
        assertEquals(LeasePolicy.GENERIC, LeasePolicy.pinMessage("made_up_code"))
    }

    @Test fun pairingClosedCopyFitsBothKindsOfHub() { // 1.38 re-check R1, R2
        val m = LeasePolicy.PAIRING_CLOSED
        assertTrue(m.contains("catseye_hub.py code"))
        assertTrue(m.contains("New code") && m.contains("Settings > Hub and sync"))
        assertTrue(LeasePolicy.GENERIC.contains("Settings > Advanced > Updates and help"))
    }

    @Test fun createPinSealsOnlyTheNewPin() {
        val (c, bodies) = client { _, _, _ -> 200 to Json.obj("ok" to true, "pin_set" to true) }
        assertNull(c.createPin("2468"))
        assertTrue(bodies.single().contains("edit_enc"))
        assertFalse(bodies.single().contains("2468"))
    }

    @Test fun streamsCarrySetupUntil() {
        val (c, _) = client { _, _, _ -> 200 to Json.obj("home_login" to null, "priority" to false, "pin_set" to false, "setup_until" to 1234L,
            "logins" to emptyList<Any>(), "streams" to emptyList<Any>()) }
        assertEquals(1234L, c.streams()!!.setupUntil)
    }

    @Test fun renameSelfReportsANameClash() {
        val (c, _) = client { p, _, _ -> if (p == "/v1/device/name") 409 to Json.obj("error" to "name_taken") else 200 to "{}" }
        assertEquals("name_taken", c.renameSelf("Bedroom"))
    }
}
