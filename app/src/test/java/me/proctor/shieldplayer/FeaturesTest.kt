package me.proctor.shieldplayer

import me.proctor.shieldplayer.sync.CatalogView
import me.proctor.shieldplayer.sync.NewEpisodes
import me.proctor.shieldplayer.sync.ProfileLibrary
import me.proctor.shieldplayer.sync.Profiles
import me.proctor.shieldplayer.sync.RecordStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FeaturesTest {
    @Test fun lineupLanguagesAndPresets() {
        assertEquals("fr", Lineup.language("FR | Sports"))
        assertEquals("en", Lineup.language("UK: News"))
        assertEquals("es", Lineup.language("LATINO MOVIES"))
        assertNull(Lineup.language("NFL"))
        val cats = listOf("US: Sports", "FR | Cinema", "24/7 Simpsons", "NFL", "Arabic Kids")
        val only = Lineup.englishOnly(Lineup.NONE)
        assertEquals(listOf("US: Sports", "24/7 Simpsons", "NFL"), cats.filterNot { only.hides(it) })   // unknown language stays
        val loops = Lineup.hideLoops(Lineup.NONE, cats)
        assertTrue(loops.hides("24/7 Simpsons")); assertFalse(loops.hides("NFL"))
        val r = Lineup.Rules(setOf("nfl"), setOf("ar"), null)
        assertEquals(r, Lineup.parse(r.toJson()))
        assertTrue(r.hides("NFL") && r.hides("Arabic Kids") && !r.hides("FR | Cinema"))
    }

    @Test fun stallAndBackoff() {
        val d = StallDetector(10_000)
        assertFalse(d.tick(1000, 0, true)); assertFalse(d.tick(1000, 9_000, true)); assertTrue(d.tick(1000, 10_000, true))
        assertFalse(d.tick(2000, 11_000, true))           // moving again
        assertFalse(d.tick(2000, 30_000, false))          // paused isn't a stall
        assertEquals(listOf(1000L, 2000L, 4000L, 8000L), (0..3).map { StallDetector.backoffMs(it) })
    }

    @Test fun updateVersionsAndRelease() {
        assertTrue(Updates.newer("1.10", "1.9")); assertTrue(Updates.newer("v1.9", "1.8.1")); assertFalse(Updates.newer("1.8", "1.8"))
        assertFalse(Updates.newer("1.7.9", "1.8"))
        val r = Updates.parseLatest("""{"tag_name":"v1.9","body":"notes","assets":[{"name":"notes.txt","browser_download_url":"https://x.invalid/n"},{"name":"cats-eye-1.9.apk","browser_download_url":"https://x.invalid/a.apk"}]}""")!!
        assertEquals("1.9", r.version); assertEquals("https://x.invalid/a.apk", r.apkUrl)
        assertNull(Updates.parseLatest("""{"tag_name":"v2","assets":[{"name":"a.apk","browser_download_url":"http://x.invalid/a.apk"}]}"""))  // https only
        assertTrue(Updates.sameSigner(setOf("aa"), setOf("aa")))
        assertTrue(Updates.sameSigner(setOf("aa"), setOf("old", "aa")))           // a rotated key whose history includes ours
        assertFalse(Updates.sameSigner(setOf("aa", "bb"), setOf("aa")))           // every current signer must be vouched for
        assertTrue(Updates.newerCode(9, 8)); assertFalse(Updates.newerCode(8, 8)); assertFalse(Updates.newerCode(7, 8))
        assertFalse(Updates.sameSigner(setOf("aa"), setOf("cc"))); assertFalse(Updates.sameSigner(setOf("aa"), emptySet()))
    }

    @Test fun reportsAreRedacted() {
        ErrorLog.add("live", "Failed http://example.invalid:8080/live/uu/zz/1.ts from 192.168.1.4:8765 password=zz token=abcdefghijklmnopqrstuvwxyz123")
        val rep = ErrorLog.report(mapOf("version" to "1.8"))
        assertFalse(rep.contains("example.invalid")); assertFalse(rep.contains("192.168")); assertFalse(rep.contains("zz "))
        assertFalse(rep.contains("abcdefghijklmnopqrstuvwxyz"))
        assertTrue(rep.contains("<url>") && rep.contains("password=<redacted>"))
    }

    @Test fun sleepTimer() {
        assertNull(SleepTimer.state(null, 5)); assertNull(SleepTimer.state(200_000, 100_000))
        assertEquals("warning", SleepTimer.state(150_000, 100_000)); assertEquals("sleep", SleepTimer.state(100_000, 100_000))
    }

    @Test fun watchedSyncsAndFinishingMarks() {
        val store = RecordStore("d")
        val show = Show("8", "Comet Season (2024)", null, null, null, null, null, "c", 0)
        val movie = Movie("5", "Paper Harbor (2026)", null, null, "c", 0, "mkv")
        val lib = ProfileLibrary(store, Profiles(store).add("P").id, CatalogView(emptyList(), listOf(movie), listOf(show)), "a")
        lib.setWatched(show, listOf(NewEpisodes.code(1, 1), NewEpisodes.code(1, 2)), true)
        lib.setWatched(show, listOf(NewEpisodes.code(1, 2)), false)
        assertEquals(setOf(NewEpisodes.code(1, 1)), lib.watchedCodes(show))
        lib.saveResume(ResumePoint('e', "e3", "8", 2_300_000, 2_400_000, 5, "S1:E3"))    // finished: checkmark
        assertTrue(NewEpisodes.code(1, 3) in lib.watchedCodes(show))
        lib.saveResume(ResumePoint('m', "5", null, 5_900_000, 6_000_000, 6))
        assertTrue(lib.movieWatched(movie))
        assertTrue(store.dirtyRecords().any { it.key.contains("/watched/") })              // synced like everything else
    }
}
