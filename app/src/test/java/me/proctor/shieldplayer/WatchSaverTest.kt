package me.proctor.shieldplayer

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** Review M8: the last watch of a channel was saved on the closing screen's (cancelled) scope, so it never ran. */
class WatchSaverTest {
    private fun watched(): FeedWatch = FeedWatch("7").apply { ready(0); sample(1080, 50f, "h264", 6_000_000) }

    @Test fun aCancelledScreenScopeDropsTheSaveButTheSaverDoesNot() {
        val screen = CoroutineScope(Job()); screen.cancel() // onDispose: the composition's scope is being cancelled
        val old = AtomicInteger()
        screen.launch { old.incrementAndGet() } // what 1.16.1's endWatch did
        Thread.sleep(50)
        assertEquals(0, old.get())

        val done = CountDownLatch(1)
        assertTrue(WatchSaver.save(watched(), 10_000) { done.countDown() })
        assertTrue("the save ran after the screen closed", done.await(2, TimeUnit.SECONDS))
    }

    @Test fun nothingWorthKeepingIsNotQueued() {
        assertFalse(WatchSaver.save(FeedWatch("8"), 10_000) { error("should not run") })
    }
}
