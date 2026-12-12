package me.proctor.shieldplayer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 1.30: intros matched by the hub (records `intro/<episode key>`), and the order chapter > matched > learned. */
class IntroMatchedTest {
    private fun player() = listOf(java.io.File("src/main/java/me/proctor/shieldplayer/ui"), java.io.File("app/src/main/java/me/proctor/shieldplayer/ui"))
        .first { it.isDirectory }.resolve("VodPlayerScreen.kt").readText()

    @Test fun aMatchSyncedMidEpisodeIsReadAgain() {
        // Review 1.30 #10: the player re-reads intro/<episode> whenever sync changes records, not only on a new episode.
        val src = player()
        org.junit.Assert.assertTrue("matchedIntro must be keyed on sync's data version", Regex("""val matchedIntro = remember\([^)]*\bsyncVersion\b""").containsMatchIn(src))
        org.junit.Assert.assertTrue("syncVersion must follow SyncManager.dataVersion", src.contains("dataVersion.collectAsState()"))
    }

    @Test fun keyIsTheHubsEpisodeKey() {
        // The hub writes intro/<show key>.sNNeMM (hub/catseye_intro_job.py episode_key).
        assertEquals("intro/s.tmdb.95480.s02e05", IntroMatched.key("s.tmdb.95480", 2, 5))
        assertEquals("intro/s.t.dark.2017.s01e10", IntroMatched.key("s.t.dark.2017", 1, 10))
    }

    @Test fun parsesAPlausibleMatchOnly() {
        assertEquals(ChapterMark(62_000, 102_000, "Intro"), IntroMatched.parse("""{"start":62000,"end":102000,"src":"match"}"""))
        assertNull(IntroMatched.parse(null))                                         // deleted or missing
        assertNull(IntroMatched.parse("not json"))
        assertNull(IntroMatched.parse("""{"start":62000}"""))
        assertNull(IntroMatched.parse("""{"start":62000,"end":65000}"""))           // too short
        assertNull(IntroMatched.parse("""{"start":0,"end":400000}"""))              // too long
        assertNull(IntroMatched.parse("""{"start":700000,"end":740000}"""))         // past the scanned 10 minutes
        assertNull(IntroMatched.parse("""{"start":-1,"end":40000}"""))
    }

    @Test fun chapterBeatsMatchedBeatsLearned() {
        val chapter = ChapterMark(30_000, 75_000, "Opening")
        val matched = IntroMatched.parse("""{"start":62000,"end":102000}""")!!
        val learned = IntroLearn.chapter(60_000, 100_000)
        assertEquals(chapter to IntroMatched.Source.CHAPTER, IntroMatched.pick(chapter, matched, learned))
        assertEquals(matched to IntroMatched.Source.MATCHED, IntroMatched.pick(null, matched, learned))
        assertEquals(learned to IntroMatched.Source.LEARNED, IntroMatched.pick(null, null, learned))
        assertEquals(null to IntroMatched.Source.NONE, IntroMatched.pick(null, null, null))
    }

    @Test fun aMatchPastTheEpisodesEndIsIgnored() {
        val v = """{"start":62000,"end":102000}"""
        assertEquals(ChapterMark(62_000, 102_000, "Intro"), IntroMatched.parse(v, 0))          // duration not known yet
        assertEquals(ChapterMark(62_000, 102_000, "Intro"), IntroMatched.parse(v, 1_800_000))
        assertNull(IntroMatched.parse(v, 90_000))                                            // a 90 s clip can't hold it
    }
}
