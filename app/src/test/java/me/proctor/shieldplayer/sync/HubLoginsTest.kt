package me.proctor.shieldplayer.sync

import me.proctor.shieldplayer.Credentials
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Final check 1.17 H2: a login that came from the hub never plays without a lease. If the hub can't be asked, the TV
 * says "Can't reach your home hub" (HubWords.DOWN); a login typed in by hand that never came from the hub keeps the old unleased fallback.
 */
class HubLoginsTest {
    private val pool = Credentials("http://provider.example:8080", "house1", "pw-a")
    private val typed = Credentials("http://other.example", "mine", "pw-b")

    @Test fun aLoginFromTheHubIsRefusedWhenTheHubIsDown() {
        val fromHub = setOf(HubLogins.key(pool))
        val a = HubLogins.whenHubDown(pool, fromHub)
        assertTrue(a is SyncManager.Access.Busy)
        assertEquals(LeasePolicy.HUB_DOWN, (a as SyncManager.Access.Busy).message)
        assertTrue(a.message.startsWith(HubWords.DOWN))
    }

    @Test fun aLoginTypedByHandKeepsTheFallback() {
        val fromHub = setOf(HubLogins.key(pool))
        assertEquals(SyncManager.Access.Ok(typed, null, null), HubLogins.whenHubDown(typed, fromHub))
        assertEquals(SyncManager.Access.Ok(typed, null, null), HubLogins.whenHubDown(typed, emptySet()))
    }

    @Test fun aPreferredLocalLoginThatCameFromTheHubIsRefusedToo() {
        val fromHub = setOf(HubLogins.key(pool))
        assertTrue(HubLogins.whenHubDown(typed, fromHub, play = pool) is SyncManager.Access.Busy)
    }

    @Test fun theKeyMatchesTheSameAccountAndNeverHoldsTheLogin() {
        // Same provider host and username = same account, whatever the scheme, port or path or password.
        assertEquals(HubLogins.key(pool), HubLogins.key(Credentials("https://PROVIDER.example/", "house1", "changed")))
        assertFalse(HubLogins.key(pool) == HubLogins.key(Credentials("http://provider.example:8080", "house2", "pw-a")))
        val k = HubLogins.key(pool)
        assertFalse(k.contains("house1") || k.contains("provider") || k.contains("pw-a"))
        assertEquals(32, k.length)
    }
}
