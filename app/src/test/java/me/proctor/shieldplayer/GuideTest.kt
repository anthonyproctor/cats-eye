package me.proctor.shieldplayer

import me.proctor.shieldplayer.guide.EpgKey
import me.proctor.shieldplayer.guide.GridMath
import me.proctor.shieldplayer.guide.GuideBuilder
import me.proctor.shieldplayer.guide.GuideCache
import me.proctor.shieldplayer.guide.GuideData
import me.proctor.shieldplayer.guide.Xmltv
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.StringReader
import java.nio.file.Files
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset

class GuideTest {
    private fun fixture(name: String) = javaClass.classLoader!!.getResource(name)!!.readText()
    private fun utc(y: Int, mo: Int, d: Int, h: Int, mi: Int) = LocalDateTime.of(y, mo, d, h, mi).toEpochSecond(ZoneOffset.UTC)

    @Test fun xmltvTimeFormats() {
        val t = utc(2026, 11, 28, 18, 0)
        assertEquals(t, Xmltv.parseTime("20261128180000 +0000"))
        assertEquals(t, Xmltv.parseTime("20261128120000 -0600"))
        assertEquals(t, Xmltv.parseTime("20261128190000 +0100"))
        assertEquals(t, Xmltv.parseTime("20261128190000 +01:00"))
        assertEquals(t, Xmltv.parseTime("20261128180000"))            // no zone = UTC
        assertEquals(t, Xmltv.parseTime("202611281800"))              // no seconds
        assertEquals(t, Xmltv.parseTime("20261128180000Z"))
        assertEquals(utc(2026, 11, 28, 18, 0), Xmltv.parseTime("20261128233000 +0530"))
        assertEquals(utc(2026, 11, 28, 18, 0), Xmltv.parseTime("20261128234500 +0545")) // Nepal
        assertNull(Xmltv.parseTime("bad"))
        assertNull(Xmltv.parseTime("2026112818"))
        assertNull(Xmltv.parseTime("20261328180000 +0000")) // month 13
        assertNull(Xmltv.parseTime(null))
    }

    @Test fun parsesAndKeepsOnlyWantedChannels() {
        val desc = ByteArrayOutputStream()
        val b = GuideBuilder(setOf("fake.news", "fake.sports"), utc(2026, 11, 28, 0, 0), utc(2026, 11, 30, 0, 0), desc)
        val seen = Xmltv.parse(StringReader(fixture("guide.xml")), b)
        assertEquals(8, seen)
        val g = b.build(0, null)
        val news = g.list("Fake.News")!!
        assertEquals(3, news.size) // three spellings of the same id match
        assertEquals("Late <Edition>", g.title(news, news.indexAt(utc(2026, 11, 28, 19, 30))))
        assertEquals("Evening & Weather", g.title(news, 0)) // first title wins, entities decoded
        // Missing stop filled with a default length
        val last = news.size - 1
        assertEquals(utc(2026, 11, 28, 20, 0), news.starts[last])
        assertTrue(news.stops[last] > news.starts[last])
        val sports = g.list(" FAKE.SPORTS ")!!
        assertEquals(2, sports.size) // bad time and empty title dropped
        assertNull(g.list("Other.Channel"))
        val descText = String(desc.toByteArray())
        assertTrue(descText.contains("Headlines <tonight> été"))
    }

    @Test fun epgIdMatching() {
        assertEquals("espn.us", EpgKey.of("  ESPN.us "))
        assertNull(EpgKey.of(""))
        assertNull(EpgKey.of(null))
        val b = GuideBuilder(null, 0, Long.MAX_VALUE, null)
        b.programme("ESPN.us", 100, 200, "A", null)
        val g = b.build(0, null)
        assertNotNull(g.list("espn.us"))
        assertNotNull(g.list("ESPN.US"))
        assertNull(g.list("espn"))
        assertNull(g.list(null))
    }

    @Test fun overlapsAndOrderAreCleaned() {
        val b = GuideBuilder(null, 0, Long.MAX_VALUE, null)
        b.programme("c", 300, 400, "C", null)
        b.programme("c", 100, 250, "A", null) // overlaps B
        b.programme("c", 200, 300, "B", null)
        b.programme("c", 200, 300, "B dup", null)
        val g = b.build(0, null)
        val l = g.list("c")!!
        assertEquals(listOf(100L, 200L, 300L), (0 until l.size).map { l.starts[it] })
        assertEquals(200L, l.stops[0]) // trimmed to the next start
        assertEquals(1, l.indexAt(250))
        assertEquals(-1, l.indexAt(50))
        assertEquals(0, l.firstEndingAfter(50))
        assertEquals(3, l.firstEndingAfter(400))
    }

    /**
     * Garage 1.17: FOX SPORTS 1's 12:00 to 3:00 AM game was blank at the now line (2:30) while the header showed it.
     * The suspect was firstEndingAfter; it does return a programme that began before the window. The real cause was
     * the guide cell's width being capped at the lane's width (GuideScreen ProgramCell), fixed there.
     */
    @Test fun programmeThatBeganBeforeTheWindowIsReturned() {
        val midnight = utc(2026, 11, 30, 7, 0) // 12:00 AM MST
        val b = GuideBuilder(null, 0, Long.MAX_VALUE, null)
        b.programme("fs1", midnight - 3600, midnight, "Before", null)
        b.programme("fs1", midnight, midnight + 3 * 3600, "College Football", null)
        b.programme("fs1", midnight + 3 * 3600, midnight + 4 * 3600, "After", null)
        val g = b.build(0, null)
        val l = g.list("fs1")!!
        val now = midnight + 2 * 3600 + 30 * 60 // 2:30 AM, the grid's first column
        // The window the grid asks for begins after the game started (any from inside the game) and well before it.
        for (from in listOf(now, now - 1, midnight + 1, midnight - 2 * 3600)) {
            val i = l.firstEndingAfter(from)
            val titles = generateSequence(i) { it + 1 }.takeWhile { it < l.size && l.starts[it] < now + 3600 }.map { g.title(l, it) }.toList()
            assertTrue("from=$from gave $titles", "College Football" in titles)
        }
        assertEquals("College Football", g.title(l, l.firstEndingAfter(now)))
        assertEquals(l.firstEndingAfter(now), l.indexAt(now))
        // And the cell is as wide as the whole game, far wider than the lane (about 113 minutes at 6 dp per minute).
        assertEquals(180 * 6f, GridMath.width(l.starts[1], l.stops[1], 6f))
    }

    @Test fun cacheRoundTripAndExpiry() {
        val dir = Files.createTempDirectory("guide").toFile()
        val descFile = GuideCache.descFile(dir)
        val now = utc(2026, 11, 28, 18, 0)
        descFile.outputStream().use { out ->
            val b = GuideBuilder(null, now - 3600, now + 3 * 86400, out)
            b.programme("x", now, now + 1800, "Show", "About the show")
            GuideCache.write(dir, b.build(now * 1000, descFile))
        }
        val g = GuideCache.read(dir)!!
        val l = g.list("x")!!
        assertEquals("Show", g.title(l, 0))
        assertEquals("About the show", g.description(l, 0))
        assertFalse(GuideCache.isStale(g, now * 1000 + 3600_000))
        assertTrue(GuideCache.isStale(g, now * 1000 + GuideCache.MAX_AGE_MS + 1))
        assertTrue(GuideCache.isStale(g, now * 1000 - 2 * 3600_000)) // fetched "in the future"
        val short = GuideData(now * 1000, now, now + 3600, arrayOf(), emptyMap(), null)
        assertTrue(GuideCache.isStale(short, now * 1000)) // covers less than 6 h ahead
        assertTrue(GuideCache.isStale(null, now * 1000))
        assertNull(GuideCache.read(File(dir, "missing")))
        dir.deleteRecursively()
    }

    @Test fun gridSlotsAndMidnight() {
        val z = ZoneId.of("America/Denver")
        val t = LocalDateTime.of(2026, 11, 28, 23, 47).atZone(z).toEpochSecond()
        val slot = GridMath.floorToSlot(t, z)
        assertEquals(LocalDateTime.of(2026, 11, 28, 23, 30).atZone(z).toEpochSecond(), slot)
        // A programme 23:30 to 00:30 is 60 minutes wide; midnight starts a new day.
        val start = slot
        val stop = LocalDateTime.of(2026, 11, 29, 0, 30).atZone(z).toEpochSecond()
        assertEquals(60f * 6f, GridMath.width(start, stop, 6f), 0.001f)
        val slots = GridMath.slots(start, stop + 1, z)
        assertEquals(3, slots.size)
        assertTrue(GridMath.isNewDay(slots[1], z))
        assertFalse(GridMath.isNewDay(slots[0], z))
        assertEquals("Tomorrow", GridMath.relativeDay(slots[1], t, z))
        assertEquals("Today", GridMath.relativeDay(slots[0], t, z))
    }

    @Test fun gridAcrossDst() {
        val z = ZoneId.of("America/Denver")
        // Spring forward 2026-03-08: 02:00 local doesn't exist.
        val a = LocalDateTime.of(2026, 3, 8, 1, 0).atZone(z).toEpochSecond()
        val b = LocalDateTime.of(2026, 3, 8, 4, 0).atZone(z).toEpochSecond()
        val spring = GridMath.slots(a, b, z).map { java.time.Instant.ofEpochSecond(it).atZone(z).toLocalTime().toString() }
        assertEquals(listOf("01:00", "01:30", "03:00", "03:30"), spring)
        val p1 = LocalDateTime.of(2026, 3, 8, 1, 0).atZone(z).toEpochSecond()
        val p2 = LocalDateTime.of(2026, 3, 8, 3, 0).atZone(z).toEpochSecond()
        assertEquals(60f, GridMath.width(p1, p2, 1f), 0.001f) // 1:00 to 3:00 local is one real hour
        // Fall back 2026-11-01: 01:00-02:00 happens twice.
        val c = LocalDateTime.of(2026, 11, 1, 0, 30).atZone(z).toEpochSecond()
        val fall = GridMath.slots(c, c + 3 * 3600, z).map { java.time.Instant.ofEpochSecond(it).atZone(z).toLocalTime().toString() }
        assertEquals(listOf("00:30", "01:00", "01:30", "01:00", "01:30", "02:00"), fall)
    }

    @Test fun gridInHalfHourOffsetZones() {
        val z = ZoneId.of("Asia/Kathmandu") // +05:45
        val t = LocalDateTime.of(2026, 11, 28, 10, 50).atZone(z).toEpochSecond()
        assertEquals(LocalDateTime.of(2026, 11, 28, 10, 30).atZone(z).toEpochSecond(), GridMath.floorToSlot(t, z))
    }
}
