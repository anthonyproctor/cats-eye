package me.proctor.shieldplayer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset

class CatchupTest {
    private val creds = Credentials("http://example.invalid:8080", "fake user", "p@ss")
    private val ny = ZoneId.of("America/New_York")
    private fun utc(y: Int, mo: Int, d: Int, h: Int, mi: Int) = LocalDateTime.of(y, mo, d, h, mi).toEpochSecond(ZoneOffset.UTC)

    @Test fun pathAndQueryForms() {
        val start = utc(2026, 11, 28, 23, 30) // 18:30 in New York (EST, UTC-5)
        val stop = start + 90 * 60
        assertEquals("http://example.invalid:8080/timeshift/fake%20user/p%40ss/90/2026-11-28:18-30/1001.ts",
            Catchup.pathUrl(creds, "1001", start, stop, ny))
        assertEquals("http://example.invalid:8080/streaming/timeshift.php?username=fake+user&password=p%40ss&stream=1001&start=2026-11-28:18-30&duration=90",
            Catchup.queryUrl(creds, "1001", start, stop, ny))
    }

    @Test fun serverZoneNotTvZone() {
        val t = utc(2026, 7, 4, 16, 0)
        assertEquals("2026-07-04:12-00", Catchup.startLabel(t, ny))            // EDT, UTC-4
        assertEquals("2026-07-04:10-00", Catchup.startLabel(t, ZoneId.of("America/Denver")))
        assertEquals("2026-07-04:16-00", Catchup.startLabel(t, Catchup.zone(null)))   // unknown -> UTC
        assertEquals("2026-07-04:16-00", Catchup.startLabel(t, Catchup.zone("Not/AZone")))
    }

    @Test fun acrossMidnight() {
        val start = utc(2026, 11, 29, 4, 30) // 23:30 the day before in New York
        assertEquals("2026-11-28:23-30", Catchup.startLabel(start, ny))
        assertEquals(60, Catchup.durationMinutes(start, start + 3600))
    }

    @Test fun springForward() {
        // 2026-03-08: New York jumps 02:00 EST -> 03:00 EDT. 06:30 UTC = 01:30 EST, 07:30 UTC = 03:30 EDT.
        assertEquals("2026-03-08:01-30", Catchup.startLabel(utc(2026, 3, 8, 6, 30), ny))
        assertEquals("2026-03-08:03-30", Catchup.startLabel(utc(2026, 3, 8, 7, 30), ny))
        // A show 01:30 -> 03:30 wall clock is only one real hour long.
        assertEquals(60, Catchup.durationMinutes(utc(2026, 3, 8, 6, 30), utc(2026, 3, 8, 7, 30)))
    }

    @Test fun fallBackRepeatsTheHour() {
        // 2026-11-01: 01:00-02:00 happens twice; the Xtream label can't tell them apart (documented limit).
        assertEquals("2026-11-01:01-30", Catchup.startLabel(utc(2026, 11, 1, 5, 30), ny)) // EDT
        assertEquals("2026-11-01:01-30", Catchup.startLabel(utc(2026, 11, 1, 6, 30), ny)) // EST
    }

    @Test fun durationsRoundUp() {
        assertEquals(1, Catchup.durationMinutes(0, 1))
        assertEquals(1, Catchup.durationMinutes(0, 60))
        assertEquals(2, Catchup.durationMinutes(0, 61))
        assertEquals(1, Catchup.durationMinutes(100, 50))
    }

    @Test fun archiveWindow() {
        val now = utc(2026, 11, 28, 20, 0)
        assertTrue(Catchup.isReplayable(now - 3600, now, 1))        // an hour ago
        assertTrue(Catchup.isReplayable(now - 86_400, now, 1))      // exactly one day
        assertFalse(Catchup.isReplayable(now - 86_401, now, 1))     // just outside
        assertFalse(Catchup.isReplayable(now + 60, now, 1))         // future
        assertFalse(Catchup.isReplayable(now - 3600, now, 0))       // no archive
        assertTrue(Catchup.isReplayable(now - 600, now, 1))         // on now: start over
    }

    @Test fun archiveFieldsAndTimeZoneParsed() {
        val c = Xtream.parseStreams("""[{"stream_id":1,"name":"A","category_id":"1","tv_archive":1,"tv_archive_duration":"1"},
            {"stream_id":2,"name":"B","category_id":"1","tv_archive":"0","tv_archive_duration":7},{"stream_id":3,"name":"C","category_id":"1"}]""")
        assertEquals(listOf(1, 0, 0), c.map { it.archiveDays })
        val a = Xtream.checkAuth("""{"user_info":{"auth":1,"status":"Active"},"server_info":{"timezone":"America/New_York"}}""")
        assertEquals("America/New_York", a.timeZone)
    }
}
