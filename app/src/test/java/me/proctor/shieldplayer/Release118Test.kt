package me.proctor.shieldplayer

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import me.proctor.shieldplayer.guide.GuideRepository
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/** 1.18 small fixes: C1 (cancellation isn't swallowed) and "Guide off by an hour?" (every guide time moves). */
class CatchingNotCancelTest {
    @Test fun failuresAreCaughtButCancellationIsNot() {
        assertTrue(catchingNotCancel { error("boom") }.isFailure)
        assertEquals(3, catchingNotCancel { 3 }.getOrNull())
        assertTrue(runCatching { catchingNotCancel { throw CancellationException("stop") } }.exceptionOrNull() is CancellationException)
    }

    @Test fun aCancelledJobStopsInsteadOfRunningItsFallback() = runBlocking {
        var fallback = false
        val job = launch(Dispatchers.Default) {
            val r = catchingNotCancel { delay(10_000); 1 }.getOrNull()
            if (r == null) fallback = true // what applyLibraryAsync did after a swallowed cancel (review C1)
        }
        delay(50)
        job.cancelAndJoin()
        assertFalse(fallback)
        // runCatching, for contrast, would have run it.
        var old = false
        val j2 = launch(Dispatchers.Default) { if (runCatching { delay(10_000); 1 }.getOrNull() == null) old = true }
        delay(50); j2.cancelAndJoin()
        assertTrue(old)
    }
}

@RunWith(RobolectricTestRunner::class)
class GuideShiftTest {
    @Test fun everyGuideTimeMovesByTheShift() {
        val ctx = RuntimeEnvironment.getApplication()
        val g = GuideRepository(ctx, CoroutineScope(Dispatchers.Unconfined))
        val ch = Channel("9", "News", "c", 9)
        // A programme the provider says runs 20:00 to 21:00 (epoch seconds), really 21:00 to 22:00.
        val t0 = 1_800_000_000L
        g.shortEpg["9"] = listOf(EpgEntry("Evening News", t0, t0 + 3600), EpgEntry("Late Show", t0 + 3600, t0 + 7200))
        assertEquals("Evening News", g.nowNext(ch, t0 + 60)!!.now!!.title)
        g.setShift(1)
        assertEquals(1, LivePrefs.guideShiftHours(ctx))
        val p = g.programs(ch, t0 + 3600, t0 + 3 * 3600)
        assertEquals(listOf(t0 + 3600, t0 + 7200), p.map { it.start })
        assertEquals(listOf(t0 + 7200, t0 + 10800), p.map { it.stop })
        // At the old 20:01 nothing is on yet; at 21:01 the news is.
        assertEquals(null, g.nowNext(ch, t0 + 60)?.now)
        assertEquals("Evening News", g.nowNext(ch, t0 + 3660)!!.now!!.title)
        // Review LOW 4: a reminder set while the shift was +1 moves with the next change.
        ReminderStore.save(ctx, ReminderList(listOf(Reminder("9", "News", "Late Show", t0 + 7200, t0 + 10800))))
        g.setShift(2)
        assertEquals(t0 + 10800, ReminderStore.load(ctx).items.single().start)
        g.setShift(1)
        assertEquals(t0 + 7200, ReminderStore.load(ctx).items.single().start)
        g.setShift(-30)
        assertEquals("bounded", -LivePrefs.GUIDE_SHIFT_MAX, g.shiftHours)
        g.setShift(0)
        assertEquals("Guide times as your provider sends them", LivePrefs.guideShiftWords(0))
        assertEquals("Guide times moved 1 hour later", LivePrefs.guideShiftWords(1))
        assertEquals("Guide times moved 2 hours earlier", LivePrefs.guideShiftWords(-2))
    }
}
