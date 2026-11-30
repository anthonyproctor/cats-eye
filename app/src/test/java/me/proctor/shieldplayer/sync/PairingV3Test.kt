package me.proctor.shieldplayer.sync

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigInteger
import java.net.InetAddress

/** Protocol v3 (docs/design/pairing-v3.md): the same vectors as hub/test_catseye_hub.py, plus the N-H3, replay and seal checks. */
class PairingV3Test {
    private val lan = InetAddress.getByName("192.168.1.20")
    private class Clock(var t: Long = 1_800_000_000_000L) { fun now() = t }
    private fun direct(h: HubCore, from: InetAddress = lan) = HubTransport { m, p, b, hd -> h.handle(m, p, hd.mapKeys { it.key.lowercase() }, b, from) }
    private fun hub(c: Clock, id: String = "hubA") = HubCore(id, "Hub $id", ByteArray(32) { it.toByte() }, c::now)
    private val sid = "00112233445566778899aabbccddeeff"

    @Test fun vectorsMatchTheHub() {
        val g = PairingV3.enc(PairingV3.generator("48269133", "pair", sid))
        assertEquals("65933f396b387759a58816139c5c1087", g.take(32)); assertEquals("2f20449f76f45cab", g.takeLast(16))
        val t = PairingV3.transcript("pair", sid, "aa", "bb", "hubA", "SIGN", "BOX")
        assertEquals("9312f114e651cb4ae55fbafc1a48e4def4a7736260042c267afb1b97490daf4b", HubSig.hex(t))
        val k = PairingV3.keys(ByteArray(256) { 7 }, t)
        assertEquals("7cc1d4d51d296af8ff27c1d3003d25e25aeada7e88000d808982b146a08fc1b5", k.devConfirm)
        assertEquals("05b1695dff1874c34aeec76a2c50057e80a5d57b9efa4cebdcff1139226df9aa", HubSig.hex(k.hubKey))
        assertEquals("0ad5c5cc5eb619374fd120a11c7631f66e66145aa6afbe1564d733f75d6cb0a3", HubSig.hex(k.seal))
        assertEquals("2BC2 1702 8494 4D96", PairingV3.fingerprint("SIGN", "BOX"))
        assertEquals("2e9554e71f4dcf9ba0b7ca21ba4edf6c390e19905aa64763a16e5f8ecf120013", PairingV3.doneMac(k.hubKey, t, "dev1", "hubA", "device", "hsc1.x"))
    }

    @Test fun opensATokenSealedByTheHubAndHkdfMatchesRfc5869() {
        val priv = PairingV3.loadPrivate("MIGHAgEAMBMGByqGSM49AgEGCCqGSM49AwEHBG0wawIBAQQgAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAq1SpjOsfCtKhRANCAAQ+16KOxkjtzl1bfiUvayqvu0SDURSiSzyqj3EPZJk7wlcRo0zckikIC2OfCZd/63ypHszhZJv+qK2Fxysgat5+")
        val pub = PairingV3.loadPublic("MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAEPteijsZI7c5dW34lL2sqr7tEg1EUoks8qo9xD2SZO8JXEaNM3JIpCAtjnwmXf+t8qR7M4WSb/qithccrIGrefg==")!!
        val tok = "ecs1.BNtN98KjWzgBrDPNak8tK_65Kk9fpB4S_W_VO0VZ8CzGJgt9juqhFfRXnlTLq4WILhz2xW4e0UBrP7YogJp-l-i2GIswBMiZgSqdtA_75bqBfTtfk0eplV2EB2EGpPJIX_eHfmdfhQ97YueGD8V2S_mDJOs"
        assertEquals("{\"password\":\"Cats Eye\"}", String(PairingV3.open(priv, pub, tok, PairingV3.aad("/v1/logins/add", sid))!!))
        assertNull(PairingV3.open(priv, pub, tok, PairingV3.aad("/v1/admin/keys", sid))) // bound to the request
        // RFC 5869 test case 1
        val okm = PairingV3.hkdf(ByteArray(13) { it.toByte() }, ByteArray(22) { 0x0b }, ByteArray(10) { (0xf0 + it).toByte() }, 42)
        assertEquals("3cb25f25faacd57a90434f64d0362f2a2d2d0a90cf1a5a4c5db02d56ecc4c5bf34007208d5b887185865", HubSig.hex(okm))
    }

    @Test fun aRecordedPairingGivesNothingToTestCodesAgainst() { // N-H3
        val c = Clock(); val h = hub(c)
        val code = h.currentCode()
        val wire = ArrayList<String>()
        val tap = HubTransport { m, p, b, hd -> wire += b; direct(h).call(m, p, b, hd).also { wire += it.json } }
        val info = SyncClient(RecordStore("tv"), tap, null, c::now).pair(code, "TV")
        assertEquals(h.fingerprint, info.creds.pin!!.fingerprint)
        val start = Json.parseObj(wire[0])!!
        for (cand in listOf(code, "00000000")) {
            // v2 sent PBKDF2(code, nonce)[0:32]: a code-only function anyone could test. Nothing like it is on the wire now.
            assertFalse(wire.any { HubSig.hex(HubSig.kdf(cand, "catseye-pair|" + Json.s(start, "sid")).copyOfRange(0, 32)) in it })
            assertNotEquals(PairingV3.enc(PairingV3.generator(cand, "pair", Json.s(start, "sid")!!)), Json.s(start, "a"))
        }
    }

    @Test fun aRogueHubGetsOneGuessAndCantPresentTheRealKey() { // N-H3
        val c = Clock(); val real = hub(c); val rogue = hub(c, "rogue")
        rogue.currentCode() // its own code, not the one the TV was given
        val tv = SyncClient(RecordStore("tv"), direct(rogue), null, c::now)
        assertThrows(Exception::class.java) { tv.pair(real.currentCode(), "TV") }
        // A rogue copying the real hub's public keys can't sign the transcript with them.
        val cloned = HubTransport { m, p, b, hd ->
            val r = direct(rogue).call(m, p, b, hd)
            if (p.endsWith("/start")) r.copy(json = r.json.replace(rogue.signPub, real.signPub).replace(rogue.boxPub, real.boxPub)) else r
        }
        assertThrows(HubUntrusted::class.java) { SyncClient(RecordStore("tv2"), cloned, null, c::now).pair(rogue.currentCode(), "TV") }
        assertNotEquals(real.fingerprint, rogue.fingerprint)
    }

    @Test fun badGroupElementsAreRefused() {
        assertNull(PairingV3.dec(PairingV3.enc(PairingV3.P.subtract(BigInteger.ONE))))
        assertNull(PairingV3.dec(PairingV3.enc(BigInteger.ONE)))
        assertTrue(PairingV3.valid(PairingV3.generator("1", "pair", sid)))
    }

    @Test fun replaysFailForTheWholeWindowAndAcrossARestart() { // N-M2
        val c = Clock(); val h = hub(c)
        val dev = SyncClient(RecordStore("tv"), direct(h), null, c::now).apply { pair(h.currentCode(), "TV") }
        val key = dev.creds!!.key; val id = dev.creds!!.deviceId
        fun call(hub: HubCore, ts: Long, nonce: String): Int {
            val sig = HubSig.requestSig(key, "GET", "/v1/prove", ts.toString(), nonce, ByteArray(0))
            return hub.handle("GET", "/v1/prove", mapOf("x-ce-device" to id, "x-ce-ts" to ts.toString(), "x-ce-nonce" to nonce, "x-ce-sig" to sig), "", lan).status
        }
        val ts = c.t
        assertEquals(200, call(h, ts, sid))
        repeat(1100) { dev.prove() } // v2 forgot a nonce after 1,024 newer ones
        assertEquals(401, call(h, ts, sid))
        c.t += HubCore.SIG_WINDOW - 1000
        assertEquals(401, call(h, ts, sid))
        c.t = ts + 60_000
        val restarted = hub(c).also { it.loadState(h.stateJson()) }
        assertEquals(401, call(restarted, ts, "ff".repeat(16))) // stamped before the restart
        assertEquals(200, call(restarted, c.t, "ee".repeat(16)))
    }

    @Test fun secretsNeverTravelInPlainBodies() { // N-M3
        val c = Clock(); val h = hub(c)
        val adm = SyncClient(RecordStore("adm"), direct(h), null, c::now).apply { pair(h.newCode("admin"), "Mac") }
        val plain = Json.obj("server" to "http://p.invalid", "username" to "u", "password" to "PlainPw9")
        val e = assertThrows(HubRefused::class.java) { adm.signed("POST", "/v1/logins/add", { plain }) }
        assertEquals("seal_required", e.code)
        assertThrows(HubRefused::class.java) { adm.signed("POST", "/v1/admin/keys", { Json.obj("name" to "tmdb", "value" to mapOf("key" to "k")) }) }
        adm.sealed("/v1/logins/add", "login_enc", plain)
        assertEquals("PlainPw9", Json.s(h.logins().single(), "password"))
        // A TV pinned at pairing seals its share the same way.
        val tv = SyncClient(RecordStore("tv"), direct(h), null, c::now).apply { pair(h.currentCode(), "TV") }
        assertTrue(tv.addLogin(PoolLogin("abcdef", "Mine", "http://q.invalid", "u", "TvPw7")) != null)
    }

    @Test fun aDroppedConfirmSpendsTheInviteCode() { // P-M1: a rogue that drops the connection gets no second guess
        val c = Clock(); val h = hub(c)
        val adm = SyncClient(RecordStore("adm"), direct(h), null, c::now).apply { pair(h.newCode("admin"), "Mac") }
        adm.signed("POST", "/v1/admin/invite", { Json.obj("device_name" to "Den") })
        var finishes = 0
        val dropping = HubTransport { m, p, b, hd ->
            if (p == "/v1/invite/finish") { finishes++; throw java.io.IOException("connection dropped") } // tests its guess, then drops
            direct(h).call(m, p, b, hd)
        }
        val tv = SyncClient(RecordStore("tv"), dropping, null, c::now)
        val ticket = tv.requestInvite("Den")
        adm.sealed("/v1/admin/invite/approve", "code_enc", Json.obj("code" to ticket.code))
        assertThrows(java.io.IOException::class.java) { tv.pickupInvite(ticket) }
        repeat(5) { // the TV polls again after the reconnect, as AppState does every 2.5 s
            val e = assertThrows(HubRefused::class.java) { tv.pickupInvite(ticket) }
            assertEquals("invite_spent", e.code)
        }
        assertEquals(1, finishes)
    }

    @Test fun aNewCodeCancelsARunStartedOnTheOldOne() { // P-M2
        val c = Clock(); val h = hub(c)
        val old = h.newCode("admin")
        var newCode = ""
        val rotateMidRun = HubTransport { m, p, b, hd ->
            if (p == "/v1/pair/finish") newCode = h.newCode("admin").let { h.newCode("device") } // the hub's owner made new codes
            direct(h).call(m, p, b, hd)
        }
        val e = assertThrows(HubRefused::class.java) { SyncClient(RecordStore("adm"), rotateMidRun, null, c::now).pair(old, "Mac") }
        assertTrue(e.code, e.code == "run_gone")
        assertTrue(h.deviceList().isEmpty())
        assertEquals("device", SyncClient(RecordStore("tv"), direct(h), null, c::now).pair(newCode, "TV").role) // not burned
    }

    @Test fun aFutureStampedRequestCantBeReplayedAfterARestart() { // P-M3
        val c = Clock(); val h = hub(c)
        val dev = SyncClient(RecordStore("tv"), direct(h), null, c::now).apply { pair(h.currentCode(), "TV") }
        val key = dev.creds!!.key; val id = dev.creds!!.deviceId
        fun call(hub: HubCore, ts: Long, nonce: String): Pair<Int, String?> {
            val sig = HubSig.requestSig(key, "GET", "/v1/prove", ts.toString(), nonce, ByteArray(0))
            val r = hub.handle("GET", "/v1/prove", mapOf("x-ce-device" to id, "x-ce-ts" to ts.toString(), "x-ce-nonce" to nonce, "x-ce-sig" to sig), "", lan)
            return r.status to Json.s(Json.parseObj(r.json), "error")
        }
        assertEquals(401 to "bad_time", call(h, c.t + 60_001, "aa".repeat(16))) // too far ahead
        val ts = c.t + 59_000
        assertEquals(200, call(h, ts, sid).first)
        c.t += 20_000 // restarted before the stamp, so `started` doesn't cover it
        val restarted = hub(c).also { it.loadState(h.stateJson()) }
        assertEquals(401 to "replay", call(restarted, ts, sid))
        assertEquals(200, call(restarted, c.t, "ee".repeat(16)).first)
    }

    @Test fun anApprovedInviteDiesWhenPairingClosesOrItGetsOld() { // P-M4
        val c = Clock(); val h = hub(c)
        val adm = SyncClient(RecordStore("adm"), direct(h), null, c::now).apply { pair(h.newCode("admin"), "Mac") }
        adm.signed("POST", "/v1/admin/invite", { Json.obj("device_name" to "Den") })
        val late = HubTransport { m, p, b, hd -> if (p == "/v1/invite/finish") c.t += HubCore.PAIR_TTL + 1; direct(h).call(m, p, b, hd) }
        val tv = SyncClient(RecordStore("tv"), late, null, c::now)
        val t1 = tv.requestInvite("Den")
        adm.sealed("/v1/admin/invite/approve", "code_enc", Json.obj("code" to t1.code))
        assertEquals("invite_gone", assertThrows(HubRefused::class.java) { tv.pickupInvite(t1) }.code)
        // Pairing closes (too many wrong codes) between approval and the TV's confirm.
        h.newCode("device") // twenty wrong code guesses from elsewhere on the LAN close pairing
        fun wrongGuesses() = repeat(HubCore.WRONG_BUDGET) { i ->
            val ip = direct(h, InetAddress.getByName("192.168.2.${i + 1}")); val id = "%032x".format(i)
            ip.call("POST", "/v1/pair/start", Json.obj("sid" to id, "a" to PairingV3.Run("00000000", "pair", id, java.security.SecureRandom()).publicHex), emptyMap())
            ip.call("POST", "/v1/pair/finish", Json.obj("sid" to id, "confirm" to "00"), emptyMap())
        }
        val tv2 = SyncClient(RecordStore("tv2"), HubTransport { m, p, b, hd -> if (p == "/v1/invite/finish") wrongGuesses(); direct(h).call(m, p, b, hd) }, null, c::now)
        val t2 = tv2.requestInvite("Den")
        adm.sealed("/v1/admin/invite/approve", "code_enc", Json.obj("code" to t2.code))
        assertEquals("pairing_closed", assertThrows(HubRefused::class.java) { tv2.pickupInvite(t2) }.code)
        assertEquals(1, h.deviceList().size) // only the admin
    }

    @Test fun theIdentitySurvivesARestart() {
        val c = Clock(); val h = hub(c)
        val again = hub(c).also { it.loadState(h.stateJson()) }
        assertEquals(h.fingerprint, again.fingerprint)
        assertFalse(h.stateJson().contains(h.signPub.take(0) + "MIGHAgEA")) // private keys are only stored encrypted
    }
}
