package me.proctor.shieldplayer.sync

import me.proctor.shieldplayer.Credentials
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 1.17 (found on the spare Shield): joining a hub signs a fresh TV in from the pool; TVs get distinct names. */
class HubJoinTest {
    @Test fun aFreshTvThatJoinsSignsInFromThePool() {
        assertTrue(HubSignIn.shouldTry(joined = true, hasOwnLogin = false, onSignInScreen = true))
        assertFalse("a TV with its own login keeps it", HubSignIn.shouldTry(true, true, true))
        assertFalse("not while it's elsewhere", HubSignIn.shouldTry(true, false, false))
        assertEquals("Signed in through your home hub (raspberrypi)", HubSignIn.signedInNote("raspberrypi"))
        assertNull(HubSignIn.message(HubSignIn.Result.Got(Credentials("http://x", "u", "p")), "raspberrypi"))
        // Plain words when it can't, and the form stays.
        assertTrue(HubSignIn.message(HubSignIn.Result.NoLogins, "raspberrypi")!!.contains("has no logins yet"))
        assertTrue(HubSignIn.message(HubSignIn.Result.AllInUse, "raspberrypi")!!.contains("Every login on your home hub (raspberrypi) is in use"))
        assertTrue(HubSignIn.message(HubSignIn.Result.Unreachable, "raspberrypi")!!.contains("Couldn't reach"))
        // Nothing secret in a message.
        listOf(HubSignIn.Result.NoLogins, HubSignIn.Result.AllInUse, HubSignIn.Result.Unreachable).forEach { assertFalse(HubSignIn.message(it, "hub")!!.contains("http")) }
    }

    @Test fun deviceNamesAreDistinctByDefault() {
        assertEquals("SHIELD Android TV 7f3a", DeviceNames.default(null, "SHIELD Android TV", "c0ffee12d7f3a"))
        assertEquals("SHIELD Android TV 7f3a", DeviceNames.default("SHIELD Android TV", "SHIELD Android TV", "c0ffee12d7f3a")) // the system name is just the model
        assertEquals("Bedroom Shield", DeviceNames.default("Bedroom Shield", "SHIELD Android TV", "c0ffee12d7f3a"))
        assertEquals("TV 1234", DeviceNames.default(null, null, "ab-1234"))
        val a = DeviceNames.default(null, "SHIELD Android TV", "aaaa1111"); val b = DeviceNames.default(null, "SHIELD Android TV", "bbbb2222")
        assertFalse(a == b)
        assertTrue(DeviceNames.default("x".repeat(100), "SHIELD", "id").length <= 40) // hub names are capped
    }
}
