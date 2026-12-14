package me.proctor.shieldplayer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 1.28: Skip Intro learned per show from the viewer's own skips. */
class IntroLearnTest {
    private class MapKV : KeyValue {
        val m = HashMap<String, String>()
        override fun get(key: String) = m[key]
        override fun put(key: String, value: String) { m[key] = value }
    }

    @Test fun whatCountsAsSkippingAnIntro() {
        assertTrue(IntroLearn.looksLikeIntroSkip(62_000, 122_000))      // a minute in, a minute skipped
        assertTrue(IntroLearn.looksLikeIntroSkip(0, 30_000))
        assertFalse(IntroLearn.looksLikeIntroSkip(62_000, 72_000))      // one 10 s tap: just impatience
        assertFalse(IntroLearn.looksLikeIntroSkip(20 * 60_000L, 21 * 60_000L)) // mid-episode
        assertFalse(IntroLearn.looksLikeIntroSkip(60_000, 60_000 + 5 * 60_000L)) // skipping 5 min isn't an intro
    }

    @Test fun twoBurstsJoin() {
        val first = IntroLearn.merge(null, 62_000, 92_000)
        assertEquals(62_000L to 92_000L, first)
        assertEquals(62_000L to 122_000L, IntroLearn.merge(first, 94_000, 122_000))
        assertEquals(300_000L to 330_000L, IntroLearn.merge(first, 300_000, 330_000)) // far away: a new jump
    }

    @Test fun teachesAndOffersWithALead() {
        val l = IntroLearner(MapKV())
        assertNull(l.learned("s8"))
        l.teach("s8", 62_000, 122_000)
        val c = l.learned("s8")!!
        assertEquals(57_000, c.startMs); assertEquals(122_000, c.endMs)
        // The Skip button shows in that window and hides near its end.
        assertTrue(Chapters.showSkip(c, 60_000)); assertTrue(Chapters.showSkip(c, 119_000)); assertFalse(Chapters.showSkip(c, 121_000))
        assertFalse(Chapters.showSkip(c, 30_000))
    }

    @Test fun newestSkipWinsAndNonsenseIsIgnored() {
        val l = IntroLearner(MapKV())
        l.teach("s8", 62_000, 122_000)
        l.teach("s8", 70_000, 130_000)
        assertEquals(130_000, l.learned("s8")!!.endMs)
        l.teach("s8", 62_000, 66_000)                // too short: ignored, the old one stays
        assertEquals(130_000, l.learned("s8")!!.endMs)
    }

    @Test fun aQuickBigRewindForgets() {
        assertTrue(IntroLearn.undoes(5_000, 122_000, 100_000))
        assertFalse(IntroLearn.undoes(5_000, 122_000, 117_000))      // a small nudge back
        assertFalse(IntroLearn.undoes(60_000, 122_000, 100_000))     // much later: unrelated
        val l = IntroLearner(MapKV()); l.teach("s8", 62_000, 122_000); l.forget("s8")
        assertNull(l.learned("s8"))
    }

    @Test fun showsStayCappedAndIdsAreCleaned() {
        val kv = MapKV(); val l = IntroLearner(kv)
        for (i in 1..(IntroLearner.MAX_SHOWS + 5)) l.teach("show$i", 60_000, 100_000)
        assertNull(l.learned("show1"))
        assertTrue(l.learned("show${IntroLearner.MAX_SHOWS + 5}") != null)
        l.teach("a;b=c,d", 60_000, 100_000)           // separators can't break the store
        assertTrue(l.learned("a;b=c,d") != null)
    }

    @Test fun chapterBeatsLearned() {
        // 1.36: the hub's audio match is gone; chapter markers first, then the viewer's learned skip.
        val chapter = ChapterMark(30_000, 75_000, "Opening")
        val learned = IntroLearn.chapter(60_000, 100_000)
        assertEquals(chapter to IntroPick.Source.CHAPTER, IntroPick.pick(chapter, learned))
        assertEquals(learned to IntroPick.Source.LEARNED, IntroPick.pick(null, learned))
        assertEquals(null to IntroPick.Source.NONE, IntroPick.pick(null, null))
    }

    @Test fun thePlayerNoLongerReadsHubIntroRecords() {
        val src = listOf(java.io.File("src/main/java/me/proctor/shieldplayer"), java.io.File("app/src/main/java/me/proctor/shieldplayer"))
            .first { it.isDirectory }.walkTopDown().filter { it.extension == "kt" }.joinToString("\n") { it.readText() }
        assertFalse(src.contains("IntroMatched"))
        assertFalse(src.contains("\"intro/\""))
    }
}
