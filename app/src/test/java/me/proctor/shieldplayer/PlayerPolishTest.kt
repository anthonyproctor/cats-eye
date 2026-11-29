package me.proctor.shieldplayer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerPolishTest {
    private fun m(s: Long, e: Long, t: String) = ChapterMark(s * 1000, if (e < 0) -1 else e * 1000, t)
    private val dur = 180_000L

    @Test fun introFromChapterTitlesOnly() {
        val marks = listOf(m(0, 6, "Cold open"), m(6, 36, "Opening Credits"), m(36, 140, "Episode"), m(140, 180, "End Credits"))
        assertEquals(6_000L, Chapters.intro(marks, dur)!!.startMs)
        assertEquals(36_000L, Chapters.intro(marks, dur)!!.endMs)
        assertEquals(140_000L, Chapters.credits(marks, dur)!!.startMs)
        // "Opening Credits" is the intro, never the end credits.
        assertFalse(Chapters.isCreditsTitle("Opening Credits"))
        // Plain numbered chapters say nothing: no intro, no credits.
        val plain = listOf(m(0, 60, "Chapter 1"), m(60, 120, "Chapter 2"), m(120, 180, "Chapter 3"))
        assertNull(Chapters.intro(plain, dur)); assertNull(Chapters.credits(plain, dur))
        // Anime style capitals count; the lowercase words don't.
        assertTrue(Chapters.isIntroTitle("OP")); assertFalse(Chapters.isIntroTitle("Stop op art"))
        assertTrue(Chapters.isCreditsTitle("ED")); assertFalse(Chapters.isCreditsTitle("Ed's story"))
        // Too short, too long, or in the wrong half: ignored.
        assertNull(Chapters.intro(listOf(m(0, 3, "Intro")), dur))
        assertNull(Chapters.intro(listOf(m(0, 300, "Intro")), 1_000_000))
        assertNull(Chapters.intro(listOf(m(120, 150, "Intro")), dur))
        assertNull(Chapters.credits(listOf(m(10, 40, "Credits")), dur))
    }

    @Test fun missingEndsComeFromTheNextChapter() {
        val n = Chapters.normalize(listOf(m(36, -1, "Episode"), m(6, -1, "Intro"), m(170, -1, "Credits")), dur)
        assertEquals(listOf(6_000L, 36_000L, 170_000L), n.map { it.startMs })
        assertEquals(listOf(36_000L, 170_000L, 180_000L), n.map { it.endMs })
    }

    @Test fun skipShowsDuringTheIntroOnly() {
        val intro = m(6, 36, "Intro")
        assertFalse(Chapters.showSkip(intro, 5_000)); assertTrue(Chapters.showSkip(intro, 6_000))
        assertTrue(Chapters.showSkip(intro, 34_000)); assertFalse(Chapters.showSkip(intro, 34_600))
        assertFalse(Chapters.showSkip(null, 10_000))
    }

    @Test fun nextCardTiming() {
        // Credits chapter wins, then the learned time, then 25 s; always clamped to 8 s .. 6 min.
        assertEquals(40_000L, NextCard.showAtRemaining(dur, m(140, 180, "Credits"), 90_000))
        assertEquals(90_000L, NextCard.showAtRemaining(dur, null, 90_000))
        assertEquals(25_000L, NextCard.showAtRemaining(dur, null, null))
        assertEquals(NextCard.MAX_MS, NextCard.showAtRemaining(3_600_000, m(600, 3600, "Credits"), null))
        assertEquals(NextCard.MIN_MS, NextCard.showAtRemaining(dur, null, 1_000))
        assertTrue(NextCard.teaches(60_000)); assertFalse(NextCard.teaches(20 * 60_000)); assertFalse(NextCard.teaches(1_000))
    }

    private class MemKv : KeyValue {
        val m = HashMap<String, String>(); var writes = 0
        override fun get(key: String) = m[key]
        override fun put(key: String, value: String) { writes++; m[key] = value }
    }

    @Test fun learnerUsesTheMedianOnceThereAreTwo() {
        val kv = MemKv(); val l = NextCardLearner(kv)
        l.teach("42", 60_000); assertNull(l.learned("42"))
        l.teach("42", 80_000); assertEquals(70_000L, l.learned("42"))
        l.teach("42", 75_000); assertEquals(75_000L, l.learned("42"))
        // Presses far from the end teach nothing and write nothing.
        val before = kv.writes; l.teach("42", 30 * 60_000); assertEquals(before, kv.writes)
        // Odd ids can't break the encoding.
        l.teach("a=b;c", 60_000); l.teach("a=b;c", 62_000); assertEquals(61_000L, l.learned("a=b;c")); assertEquals(75_000L, l.learned("42"))
    }

    @Test fun learnerIsBounded() {
        var map = LinkedHashMap<String, List<Long>>()
        repeat(NextCardLearner.MAX_SHOWS + 50) { i -> map = NextCardLearner.add(map, "s$i", 60_000) }
        assertEquals(NextCardLearner.MAX_SHOWS, map.size)
        assertFalse("s0" in map); assertTrue("s${NextCardLearner.MAX_SHOWS + 49}" in map)
        repeat(20) { map = NextCardLearner.add(map, "s100", 1_000L * it) }
        assertEquals(NextCardLearner.PER_SHOW, map["s100"]!!.size)
        assertEquals(map, NextCardLearner.decode(NextCardLearner.encode(map)))
    }

    @Test fun castMatchesTheLibrary() {
        val movies = listOf(Movie("1", "Night Ride (1999)", null, null, "c", 0, "mkv"), Movie("2", "Harbor Lights", null, null, "c", 0, "mkv", tmdb = "77"),
            Movie("3", "Night Ride (2015)", null, null, "c", 0, "mkv"))
        val shows = listOf(Show("9", "Night Ride", null, null, null, null, null, "c", 0), Show("8", "The Long Road", null, null, null, null, null, "c", 0, tmdb = "500"))
        val credits = listOf(
            CastMatch.Credit(false, "1234", "Night Ride", 2000),       // title + year within one: the 1999 film, not 2015
            CastMatch.Credit(false, "77", "Harbour Lights (UK title)", 1990), // tmdb id wins over a different title
            CastMatch.Credit(true, "500", "Long Road", 2010),
            CastMatch.Credit(true, null, "Not In Library", 2010),
            CastMatch.Credit(false, null, "Night Ride", 2000),          // duplicate
        )
        val hits = CastMatch.inLibrary(credits, movies, shows)
        assertEquals(listOf("m1", "m2", "s8"), hits.map { when (it) { is CastMatch.Hit.Film -> "m" + it.movie.id; is CastMatch.Hit.Series -> "s" + it.show.id } })
        // The title playing now isn't offered back.
        assertEquals(2, CastMatch.inLibrary(credits, movies, shows, excludeId = "s8").size)
        // A movie credit never matches a show with the same name.
        assertTrue(CastMatch.inLibrary(listOf(CastMatch.Credit(false, null, "The Long Road", null)), emptyList(), shows).isEmpty())
    }

    @Test fun parsesEpisodeAndPersonCredits() {
        val ep = """{"cast":[{"id":1,"name":"Pat Doe","character":"Ben","profile_path":"/a.jpg"}],
            "guest_stars":[{"id":2,"name":"Sam Roe","character":"Guest","profile_path":null},{"id":1,"name":"Pat Doe","character":"Ben"}]}"""
        val people = Tmdb.parseEpisodeCredits(ep)
        assertEquals(listOf("Pat Doe", "Sam Roe"), people.map { it.name })
        assertEquals("1", people[0].id); assertNull(people[1].photo)
        val pc = """{"cast":[{"media_type":"movie","id":5,"title":"Night Ride","release_date":"1999-05-01"},{"media_type":"tv","id":6,"name":"The Long Road","first_air_date":""}]}"""
        val c = Tmdb.parsePersonCredits(pc)
        assertEquals(CastMatch.Credit(false, "5", "Night Ride", 1999), c[0])
        assertEquals(CastMatch.Credit(true, "6", "The Long Road", null), c[1])
        // Movie details carry the person id too.
        val d = Tmdb.parse("""{"id":3,"credits":{"cast":[{"id":44,"name":"Pat Doe","character":"Ben"}]}}""", tv = false)!!
        assertEquals("44", d.cast[0].id)
    }

    @Test fun tmdbJsonCacheIsBounded() {
        val now = 10_000_000_000L
        // Count bound: newest CACHE_FILES stay.
        val many = (0 until Tmdb.CACHE_FILES + 40).map { DiskTrim.Entry("f$it", 100, now - it * 1000L) }
        val gone = Tmdb.trimPlan(many, now)
        assertEquals(40, gone.size); assertTrue("f${Tmdb.CACHE_FILES + 39}" in gone); assertFalse("f0" in gone)
        // Byte bound: oldest go first.
        val big = (0 until 10).map { DiskTrim.Entry("b$it", 2L * 1024 * 1024, now - it * 1000L) }
        val bigGone = Tmdb.trimPlan(big, now)
        assertTrue(big.filter { it.name !in bigGone }.sumOf { it.bytes } <= Tmdb.CACHE_BYTES)
        assertTrue("b9" in bigGone); assertFalse("b0" in bigGone)
    }
}
