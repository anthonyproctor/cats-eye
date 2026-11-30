package me.proctor.shieldplayer

import androidx.media3.common.C
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * Review H1 and M1 (check-1.14-1.15): Home during Test feeds re-tuned behind the launcher on a re-taken lease, and a
 * pending reconnect could open the timeshift recorder beside a test feed (two provider connections). Every provider
 * connection now opens through one gate tied to the slot taken with the login.
 */
class StreamGateTest {
    private class Fake : BaseDataSource(false) {
        var closed = 0
        override fun open(dataSpec: DataSpec): Long = C.LENGTH_UNSET.toLong()
        override fun read(buffer: ByteArray, offset: Int, length: Int): Int = length
        override fun getUri() = null
        override fun close() { closed++ }
    }

    @Test fun releasedSlotRefusesEveryOpen() {
        val ref = AtomicReference<StreamSlot?>(StreamSlot("live"))
        val player = Any()
        val src = GatedDataSource(Fake(), { ref.get() }, player, waitMs = 10)
        src.enterSlot(); src.close()
        // ON_STOP gives the login back. A late tune (the old test cleanup) must not open anything.
        val s = ref.getAndSet(null)!!
        s.release()
        try { GatedDataSource(Fake(), { s }, player, waitMs = 10).enterSlot(); fail("opened on a released slot") } catch (e: StreamSlot.Refused) {}
        try { GatedDataSource(Fake(), { ref.get() }, player, waitMs = 10).enterSlot(); fail("opened with no slot") } catch (e: StreamSlot.Refused) {}
    }

    @Test fun releaseWhileReadingEndsTheStream() {
        val s = StreamSlot("live")
        val src = GatedDataSource(Fake(), { s }, Any(), waitMs = 10)
        src.enterSlot()
        assertEquals(4, src.read(ByteArray(4), 0, 4))
        s.release()
        try { src.read(ByteArray(4), 0, 4); fail("kept reading after release") } catch (e: StreamSlot.Refused) {}
        src.close()
        assertEquals(0, s.openCount())
    }

    @Test fun recorderCannotOpenBesideADirectTestFeed() {
        val s = StreamSlot("live")
        val player = Any(); val recorder = Any()
        val direct = GatedDataSource(Fake(), { s }, player, waitMs = 50)
        direct.enterSlot() // the test feed, read straight from the provider
        val rec = GatedDataSource(Fake(), { s }, recorder, waitMs = 50)
        try { rec.enterSlot(); fail("second provider connection opened") } catch (e: StreamSlot.Refused) {}
        assertEquals(1, s.openCount())
        assertTrue(s.ownerNow() === player)
        // The same user (HLS playlist plus segment) is one stream and isn't blocked.
        GatedDataSource(Fake(), { s }, player, waitMs = 50).apply { enterSlot(); close() }
        direct.close()
        rec.enterSlot() // the hand over: once direct play closes, the recorder may open
        assertTrue(s.ownerNow() === recorder)
        rec.close()
        assertEquals(0, s.openCount())
    }

    @Test fun handoverWaitsForTheOldConnectionToClose() {
        val s = StreamSlot("live")
        val player = Any(); val recorder = Any()
        val direct = GatedDataSource(Fake(), { s }, player)
        direct.enterSlot()
        val opened = CountDownLatch(1)
        val t = Thread { GatedDataSource(Fake(), { s }, recorder, waitMs = 2_000).enterSlot(); opened.countDown() }
        t.start()
        assertFalse(opened.await(150, TimeUnit.MILLISECONDS)) // still waiting while direct play is open
        direct.close()
        assertTrue(opened.await(1, TimeUnit.SECONDS))
        t.join()
    }

    @Test fun doubleCloseFromTwoThreadsCountsOnce() {
        val s = StreamSlot("live")
        val src = GatedDataSource(Fake(), { s }, Any())
        src.enterSlot()
        val other = GatedDataSource(Fake(), { s }, src.let { Any() })
        src.close(); src.close()
        assertEquals(0, s.openCount())
        other.enterSlot(); assertEquals(1, s.openCount()); other.close()
    }

    @Test fun stopCancelsATestWithoutRetuning() {
        val g = LiveTuneGuard()
        g.testStarted()
        g.onStop() // Home pressed mid test: ON_STOP cancels the test job
        assertFalse(g.mayTune())
        // The test's finally used to do `if (index == start) retryToken++` and re-run the tune effect off screen.
        assertFalse(g.retuneAfterTest(sameChannel = true, finished = false))
        g.onStart()
        assertTrue(g.mayTune())
    }

    @Test fun backStopsATestAndGoesBackToTheBestFeed() {
        val g = LiveTuneGuard()
        g.testStarted(); g.stopTestByBack()
        assertTrue(g.retuneAfterTest(sameChannel = true, finished = false))
        assertFalse(g.retuneAfterTest(sameChannel = false, finished = false))
        g.testStarted()
        assertTrue(g.retuneAfterTest(sameChannel = true, finished = true))
        assertFalse(g.retuneAfterTest(sameChannel = true, finished = false)) // a cancel that wasn't Back
    }
}
