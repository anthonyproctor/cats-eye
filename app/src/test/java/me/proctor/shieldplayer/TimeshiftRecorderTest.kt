package me.proctor.shieldplayer

import androidx.media3.common.C
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException
import java.nio.file.Files

/**
 * H5 (final-1.13): at end of stream the recorder reconnected at once, with no sleep and no count, and filled the
 * 512 MB cap in seconds (the demo clip is read at disk speed; a provider answering 200 with a short body gets a
 * login storm). Every drop now counts, backs off exponentially, and stops at a limit.
 */
class TimeshiftRecorderTest {
    /** A stream that sends [bytes] and then ends cleanly, every time it is opened. */
    private class Ending(private val bytes: Int) : BaseDataSource(false) {
        var left = 0
        override fun open(dataSpec: DataSpec): Long { left = bytes; return C.LENGTH_UNSET.toLong() }
        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (left <= 0) return C.RESULT_END_OF_INPUT
            val n = minOf(length, left); left -= n; return n
        }
        override fun getUri() = null
        override fun close() {}
    }

    private fun tmp(): File = Files.createTempDirectory("tsr").toFile()

    @Test fun backoffScheduleAndLimit() {
        val b = RecorderBackoff()
        val waits = generateSequence { b.onDrop(everGotData = true, connectedMs = 50) }.toList()
        assertEquals(listOf(1_000L, 2_000L, 4_000L, 8_000L, 16_000L, 30_000L), waits)
        assertNull(b.onDrop(true, 50)) // the limit holds once reached
    }

    @Test fun aHealthyMinuteResetsTheQuickRetriesButNotTheSessionCap() {
        val b = RecorderBackoff(maxTries = 3, totalCap = 5)
        assertEquals(1_000L, b.onDrop(true, 10)); assertEquals(2_000L, b.onDrop(true, 10))
        assertEquals(1_000L, b.onDrop(true, RecorderBackoff.HEALTHY_MS)) // a good minute: back to the first step
        assertEquals(2_000L, b.onDrop(true, 10)); assertEquals(4_000L, b.onDrop(true, 10))
        assertNull(b.onDrop(true, RecorderBackoff.HEALTHY_MS)) // 5 reconnects this session: give up
    }

    @Test fun aStreamThatNeverSentAByteFailsAtOnce() {
        assertNull(RecorderBackoff().onDrop(everGotData = false, connectedMs = 0))
    }

    @Test fun endOfStreamBacksOffAndGivesUpInsteadOfSpinning() {
        val buffer = TimeshiftBuffer(File(tmp(), "s"), 512L shl 20, chunkBytes = 1 shl 20)
        var opens = 0
        val waits = mutableListOf<Long>()
        val rec = TimeshiftRecorder(create = { Ending(10_000) }, open = { opens++; (it as Ending).left = 10_000 },
            buffer = buffer, sleep = { waits += it })
        rec.runForTest()
        // One first connection plus one per allowed reconnect, each after a growing wait; then the buffer fails so the
        // player drops back to direct play instead of recording the same clip into the cap.
        assertEquals(RecorderBackoff.MAX_TRIES + 1, opens)
        assertEquals(listOf(1_000L, 2_000L, 4_000L, 8_000L, 16_000L, 30_000L), waits)
        assertNotNull(buffer.failed)
        assertTrue(buffer.end <= (RecorderBackoff.MAX_TRIES + 1) * 10_000L + 188L * (RecorderBackoff.MAX_TRIES + 1))
    }

    @Test fun theDemoChannelRecordsLikeALiveOneThroughATwoMinutePause() { // release check, 1.12: position lost after 2 min
        var now = 0L
        val buffer = TimeshiftBuffer(File(tmp(), "d"), 512L shl 20, chunkBytes = 1 shl 20, clock = { now })
        lateinit var rec: TimeshiftRecorder
        val clip = Ending(119_004) // the 6-second demo clip, which ends every time it's read
        val live = DemoLiveSource(clip, DemoLiveSource.DEMO_TS_BYTES_PER_SECOND, clock = { now }, sleep = { ms -> now += ms; if (now > 180_000) rec.stop() },
            openInner = { d, _ -> (d as Ending).left = 119_004 })
        rec = TimeshiftRecorder(create = { live }, open = { (it as DemoLiveSource).start(null) }, buffer = buffer, clock = { now }, sleep = { now += it })
        rec.runForTest()
        assertNull(buffer.failed) // never gave up
        val perSecond = DemoLiveSource.DEMO_TS_BYTES_PER_SECOND
        assertTrue(buffer.end in (180 * perSecond)..(181 * perSecond + DemoLiveSource.HEAD_START)) // real time, not a burst
        // A byte from two minutes ago maps back to about two minutes ago, so a paused picture keeps its place.
        val t = buffer.timeAt(60 * perSecond + DemoLiveSource.HEAD_START)!!
        assertTrue("byte at 60 s arrived at $t", t in 59_000L..61_000L)
    }
}
