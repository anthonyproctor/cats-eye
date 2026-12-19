package me.proctor.shieldplayer.sync

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress

/**
 * 1.38: the household PIN on a TV's built-in hub. The person at the hub TV makes it from Settings (a direct call, no
 * request); no other TV, and nothing on the network, can make, change or clear it; priority stays unsupported.
 */
class BuiltInHubPinTest {
    private class Clock(var t: Long = 1_800_000_000_000L) { fun now() = t }
    private val lan = InetAddress.getByName("192.168.1.31")
    private val key = ByteArray(32) { (it * 3).toByte() }
    private fun hub(c: Clock, saved: (String) -> Unit = {}) = HubCore("hubP", "Hub TV", key, c::now, persist = { saved(it()) })
    private fun via(h: HubCore, from: InetAddress) = HubTransport { m, p, b, hd -> h.handle(m, p, hd.mapKeys { it.key.lowercase() }, b, from) }
    private fun tv(h: HubCore, c: Clock, name: String) = SyncClient(RecordStore(name, c::now), via(h, lan), null, c::now).apply { pair(h.currentCode(), name) }

    @Test fun hubTvMakesThePinOnceWithFourToEightDigits() {
        val h = hub(Clock())
        assertFalse(h.pinSet())
        for (bad in listOf("123", "123456789", "12a4", "", " 1234")) assertEquals(bad, "bad_pin", h.createPinHere(bad))
        assertFalse(h.pinSet())
        assertNull(h.createPinHere("4815"))
        assertTrue(h.pinSet())
        assertEquals("pin_exists", h.createPinHere("99999999"))
        assertTrue(h.pinMatches("4815"))
        assertFalse(h.pinMatches("99999999"))
        assertFalse(h.pinMatches(null))
    }

    @Test fun pinIsHashedEncryptedAndSurvivesARestart() {
        val c = Clock(); var state = ""
        val h = hub(c) { state = it }
        assertNull(h.createPinHere("27182818"))
        assertTrue(state.isNotEmpty())
        assertFalse("the PIN is never stored plain", state.contains("27182818"))
        assertFalse("nor its salt and hash in the clear", state.contains("\"hash\""))
        val again = HubCore("hubP", "Hub TV", key, c::now).apply { loadState(state) }
        assertTrue(again.pinSet())
        assertTrue(again.pinMatches("27182818"))
        // Another hub's key can't read it.
        val other = HubCore("hubP", "Hub TV", ByteArray(32) { 7 }, c::now).apply { loadState(state) }
        assertFalse(other.pinMatches("27182818"))
    }

    @Test fun savingOpenSubtitlesOrLoginsKeepsThePin() {
        val h = hub(Clock())
        assertNull(h.createPinHere("4815"))
        // SyncManager saves OpenSubtitles settings on the hub TV through this merge; it keeps only logins and keys.
        h.writeSecrets(h.mergeSecrets(mapOf("opensubtitles" to mapOf("apikey" to "made-up")), h.readSecrets()))
        assertTrue(h.pinSet())
        assertTrue(h.pinMatches("4815"))
    }

    @Test fun hubTvClearsAForgottenPin() {
        val h = hub(Clock())
        assertNull(h.createPinHere("4815"))
        h.resetPinHere()
        assertFalse(h.pinSet())
        assertFalse(h.pinMatches("4815"))
        assertNull(h.createPinHere("1623"))
        assertTrue(h.pinMatches("1623"))
    }

    @Test fun anotherTvNeverGetsCreatePin() {
        val c = Clock(); val h = hub(c)
        val guest = tv(h, c, "Bedroom")
        assertEquals("pin_admin_only", guest.createPin("4815"))
        assertFalse(h.pinSet())
        // Every other way of naming a PIN write is refused the same way.
        for (op in listOf("set_pin", "change_pin", "remove_pin"))
            assertEquals(op, "pin_admin_only", guest.household(null, op, "new_pin" to "4815"))
        assertEquals("pin_admin_only", guest.household("4815", "priority", "new_pin" to "4815"))
        assertFalse(h.pinSet())
        // Once the hub TV has a PIN, another TV still can't replace or clear it.
        assertNull(h.createPinHere("1623"))
        assertEquals("pin_admin_only", guest.createPin("4815"))
        assertEquals("pin_admin_only", guest.household("1623", "remove_pin"))
        assertTrue(h.pinMatches("1623"))
    }

    @Test fun anAdminPairingCantMakeItEither() {
        val c = Clock(); val h = hub(c)
        val code = h.newCode("admin")
        val admin = SyncClient(RecordStore("cli", c::now), via(h, lan), null, c::now).apply { pair(code, "laptop") }
        assertEquals("pin_admin_only", admin.createPin("4815"))
        assertFalse(h.pinSet())
    }

    @Test fun theHubTvsOwnDeviceOverLoopbackIsRefusedToo() {
        // The hub TV talks to its own HubCore as a device through loopback (SyncManager's coreTransport). Even that
        // request path can't make the PIN: only the direct Settings call can.
        val c = Clock(); val h = hub(c)
        val (id, secret) = h.mintDevice("Hub TV")
        val self = SyncClient(RecordStore("self", c::now), via(h, InetAddress.getLoopbackAddress()), DeviceCreds(id, secret, "hubP", h.signPub, h.boxPub), c::now)
        assertEquals("pin_admin_only", self.createPin("4815"))
        assertFalse(h.pinSet())
    }

    @Test fun plainPinBodiesAreRefusedBeforeTheyAreRead() {
        val c = Clock(); val h = hub(c)
        val guest = tv(h, c, "Bedroom")
        val e = runCatching { guest.signed("POST", "/v1/streams/household", { """{"op":"create_pin","new_pin":"4815"}""" }) }.exceptionOrNull()
        assertTrue(e is HubRefused && e.status == 400 && e.code == "seal_required")
        assertFalse(h.pinSet())
    }

    @Test fun aPinBesideAValidSealIsRefused() { // 1.38 review L1
        val c = Clock(); val h = hub(c)
        val guest = tv(h, c, "Bedroom")
        for (clear in listOf("pin", "new_pin")) {
            val e = runCatching {
                guest.signed("POST", "/v1/streams/household", { n ->
                    Json.obj("edit_enc" to PairingV3.seal(h.boxPub, Json.obj("op" to "priority").toByteArray(), PairingV3.aad("/v1/streams/household", n)), clear to "4815")
                })
            }.exceptionOrNull()
            assertTrue(clear, e is HubRefused && e.status == 400 && e.code == "seal_required")
        }
    }

    @Test fun priorityStaysUnsupportedOnABuiltInHub() {
        val c = Clock(); val h = hub(c)
        assertNull(h.createPinHere("4815"))
        val guest = tv(h, c, "Bedroom")
        assertNull("no streams view: the TV says priority needs a Pi hub", guest.streams())
        assertEquals("not_found", guest.household("4815", "priority", "on" to true))
        assertEquals("not_found", guest.household("4815", "tv_code"))
    }
}
