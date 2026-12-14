package me.proctor.shieldplayer.sync

import android.content.Context
import kotlinx.coroutines.runBlocking
import me.proctor.shieldplayer.Credentials
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 1.35 review N6: the lease ledger as SyncManager wires it, end to end against the built-in hub (no network, demo
 * logins only). A crashed run's ids are released before the first lease, a granted lease is on flash, and a released
 * one is gone from it. MultiviewLeaseTest covers the ledger and the multiview flow on their own.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class LeaseLedgerWiringTest {
    private val ctx: Context get() = org.robolectric.RuntimeEnvironment.getApplication()
    private fun ledger(): List<String> =
        ctx.getSharedPreferences("leases", Context.MODE_PRIVATE).getString("live_leases", null)?.split(',')?.filter { it.isNotBlank() }.orEmpty()

    @Test fun syncManagerKeepsLeaseIdsOnFlashAndReleasesACrashedRunsIdsFirst() = runBlocking {
        // A previous run crashed holding these.
        ctx.getSharedPreferences("leases", Context.MODE_PRIVATE).edit().putString("live_leases", "OLD1,OLD2").commit()
        val sync = SyncManager.get(ctx)
        sync.addLogin(PoolLogin("L1", "Demo 1", "demo-public", "demo", "fake-1"))
        runCatching { sync.becomeHub() } // the built-in hub: a real lease path, all on this JVM
        assertEquals(SyncManager.Mode.SELF, sync.mode)
        val own = Credentials("demo-public", "demo", "fake-1")
        val a = sync.acquire(own, "live") as SyncManager.Access.Ok
        val id = a.leaseId
        assertNotNull(id)
        assertEquals(listOf(id), ledger()) // OLD1 and OLD2 were released and forgotten before this lease
        sync.release(id)
        val until = System.currentTimeMillis() + 5_000
        while (ledger().isNotEmpty() && System.currentTimeMillis() < until) Thread.sleep(20)
        assertTrue("released lease still on flash: ${ledger()}", ledger().isEmpty())
        // A second lease in the same run: nothing is drained again, and it's recorded.
        val b = sync.acquire(own, "live") as SyncManager.Access.Ok
        assertEquals(listOf(b.leaseId), ledger())
        assertFalse("OLD1" in ledger())
        sync.release(b.leaseId)
    }
}
