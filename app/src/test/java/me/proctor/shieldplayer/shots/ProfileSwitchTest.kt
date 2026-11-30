package me.proctor.shieldplayer.shots

import me.proctor.shieldplayer.LargeDemo
import me.proctor.shieldplayer.Screen
import me.proctor.shieldplayer.Tab
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Living room review #12 (and #24): switching profiles froze the UI for about 3 s each way on the 2017 Shield.
 * On the large synthetic catalog, the switch's main-thread part stays small: Home for the new profile shows at
 * once (rows still filling show a light loading state) and the heavy rebuild runs off the main thread.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w960dp-h540dp-land-xhdpi")
class ProfileSwitchTest {
    @Test fun switchingProfilesDoesNotBlockTheMainThread() {
        val h = ShotHarness(server = LargeDemo.SERVER)
        val s = h.state
        val first = s.profile!!
        val kelsey = s.addProfile("Kelsey")
        val times = ArrayList<Long>(); val commits = ArrayList<Long>()
        for (p in listOf(kelsey, first, kelsey)) {
            val t0 = System.nanoTime()
            s.chooseProfile(p)
            val ms = (System.nanoTime() - t0) / 1_000_000
            times += ms
            // Home for the new person at once, with their name, and nothing of the last person's hero.
            assertEquals(Screen.Browse(Tab.HOME), s.screen)
            assertEquals(p.id, s.profile?.id)
            h.settle(20_000) { !s.profileLoading }
            assertTrue("profile load finished", !s.profileLoading)
            commits += s.profileCommitMs
            val r0 = System.nanoTime(); s.rows(Tab.HOME); println("home rows after switch: ${(System.nanoTime() - r0) / 1_000_000} ms")
        }
        println("profile switch main-thread ms: $times, finish on main: $commits")
        assertTrue("finishing on the main thread took $commits ms (budget 250)", commits.drop(1).all { it < 250 })
        assertTrue("profile switch main-thread work $times ms (budget 150)", times.drop(1).all { it < 150 })
        h.shot("profile_switch_done", settleMs = 1_500, folder = "livingroom")
    }
}
