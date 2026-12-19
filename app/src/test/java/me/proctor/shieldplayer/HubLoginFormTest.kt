package me.proctor.shieldplayer

import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** 1.39 second opinion Q2-1 and review 1.39 H1: a login leased from the household's pool is never put in the sign-in
 *  form, and Sign out leaves the form empty. Made-up logins on an address that refuses (nothing leaves the machine). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class HubLoginFormTest {
    private val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
    private val refused = "http://127.0.0.1:9"

    private fun settle(ms: Long, done: () -> Boolean) {
        val end = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < end && !done()) { shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(40)); Thread.sleep(20) }
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun state(): AppState {
        val a = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        return AppState(a.applicationContext, a.lifecycleScope)
    }

    @Test fun aHouseholdLoginIsSavedButNeverOfferedToTheForm() {
        val c = Credentials("http://iptv.invalid:8080", "made-up", "made-up-pass")
        Prefs.save(ctx, c, fromHub = true)
        assertEquals("still signs this TV in at the next start", c, Prefs.load(ctx))
        assertTrue(Prefs.loginFromHub(ctx))
        assertNull("never shown in the sign-in fields", Prefs.loadForForm(ctx))
        Prefs.save(ctx, c)
        assertEquals("this TV's own login is", c, Prefs.loadForForm(ctx))
        Prefs.clear(ctx)
        assertNull(Prefs.loadForForm(ctx))
    }

    @Test fun aLeasedLoginThatFailsToLoadLeavesTheFormEmpty() { // review 1.39 H1 scenario A
        val s = state()
        s.loadLeased(Credentials(refused, "household-user", "household-pass"))
        settle(20_000) { s.hubSignInErr != null }
        // Re-check R2: the hub's block says why and offers Try again through the hub; no form error to retry with.
        assertNotNull("the load failed, said in the hub block", s.hubSignInErr)
        assertEquals(listOf(SetupCopy.TRY_AGAIN), s.hubSignInErr!!.buttons)
        assertNull("no form error (its Try again would submit the empty form)", s.loginError)
        assertEquals(Screen.Login, s.screen)
        assertNull("nothing kept for the form", s.lastTyped)
        assertNull(Prefs.loadForForm(ctx))
    }

    @Test fun signOutLeavesTheFormEmpty() { // review 1.39 H1 scenario B
        val s = state()
        s.signIn(refused, "own-user", "own-pass")
        settle(20_000) { s.loginError != null }
        assertEquals("F11: a typed sign-in that failed comes back filled", "own-pass", s.lastTyped?.password)
        s.signOut()
        assertNull("Sign out drops it", s.lastTyped)
        assertNull(Prefs.loadForForm(ctx))
        assertNull("no stale hub answer on a TV with no hub (L4)", s.hubSignInErr)
    }

    @Test fun aLoginLeasedBefore139IsTheHouseholds() { // re-check R1: a 1.38-style saved login, no household mark
        val c = Credentials(refused, "household-user", "household-pass")
        Prefs.save(ctx, c) // as 1.17 to 1.38 saved a leased login
        ctx.getSharedPreferences("sync", android.content.Context.MODE_PRIVATE).edit()
            .putStringSet("hub_login_keys", setOf(me.proctor.shieldplayer.sync.HubLogins.key(c.server, c.username))).commit()
        assertNull("the form never shows it, even before the start marks it", Prefs.loadForForm(ctx))
        val s = state()
        s.start()
        settle(20_000) { s.hubSignInErr != null || s.loginError != null }
        assertTrue("marked as the household's at start", Prefs.loginFromHub(ctx))
        assertNull("a failed load leaves the form empty", Prefs.loadForForm(ctx))
        assertNull(s.lastTyped)
        assertNull("no form error", s.loginError)
        assertNotNull("the hub block, with Try again through the hub", s.hubSignInErr)
    }

    @Test fun theHubListKeepsTheMostRecentlyAnswering() { // re-check R5
        fun f(i: Int) = me.proctor.shieldplayer.sync.SyncManager.Found("Hub $i", "http://10.0.0.$i:8765", null, null)
        var list = emptyList<me.proctor.shieldplayer.sync.SyncManager.Found>()
        list = me.proctor.shieldplayer.sync.DiscoveredList.answer(list, f(1)) // the real hub
        for (i in 2..60) list = me.proctor.shieldplayer.sync.DiscoveredList.answer(list, f(i)) // a burst of made-up ones
        assertEquals(me.proctor.shieldplayer.sync.SyncManager.MAX_FOUND, list.size)
        assertTrue("pushed out by the burst", list.none { it.name == "Hub 1" })
        list = me.proctor.shieldplayer.sync.DiscoveredList.answer(list, f(1)) // its next answer
        assertEquals("back, first", "Hub 1", list.first().name)
        assertEquals(me.proctor.shieldplayer.sync.SyncManager.MAX_FOUND, list.size)
    }
}
