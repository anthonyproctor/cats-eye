package me.proctor.shieldplayer.sync

import me.proctor.shieldplayer.Channel
import me.proctor.shieldplayer.KeyValue
import me.proctor.shieldplayer.ResumePoint
import me.proctor.shieldplayer.ResumeStore
import me.proctor.shieldplayer.Show
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 1.25.2 (owner: "lets make the distinction"): a finished episode isn't a finished show. */
class UpNextTest {
    private val shows = listOf(Show("8", "Selling Sunset (2019)", null, null, null, null, null, "c", 0))
    private fun lib(store: RecordStore = RecordStore("dev")) =
        ProfileLibrary(store, Profiles(store).add("Kelsey").id, CatalogView(emptyList<Channel>(), emptyList(), shows), "acct")

    private fun finish(l: ProfileLibrary, id: String, label: String, at: Long) =
        l.saveResume(ResumePoint('e', id, "8", 2_350_000, 2_400_000, at, label))

    @Test fun finishingAnEpisodeKeepsTheShowAtTheNextOne() {
        val l = lib()
        l.saveResume(ResumePoint('e', "e5", "8", 1_800_000, 2_400_000, 1_000, "S10:E5"))
        finish(l, "e5", "S10:E5", 2_000)
        l.saveResume(ResumePoint.upNext("e6", "8", "S10:E6", 2_001))
        val cw = l.continueWatching()
        assertEquals(1, cw.size)
        assertEquals("e6", cw[0].id)
        assertTrue(cw[0].isUpNext)
        assertEquals("S10:E6", cw[0].label)
        assertNull(l.resumeFor('e', "e5"))
    }

    @Test fun withoutANextEpisodeTheShowLeaves() {
        val l = lib()
        l.saveResume(ResumePoint('e', "e9", "8", 1_800_000, 2_400_000, 1_000, "S10:E9"))
        finish(l, "e9", "S10:E9", 2_000)
        assertTrue(l.continueWatching().isEmpty())
    }

    @Test fun openingTheNextEpisodeBrieflyKeepsUpNext() {
        val l = lib()
        l.saveResume(ResumePoint.upNext("e6", "8", "S10:E6", 2_001))
        l.saveResume(ResumePoint('e', "e6", "8", 5_000, 2_400_000, 3_000, "S10:E6")) // backed out after 5 s
        assertEquals(listOf("e6"), l.continueWatching().map { it.id })
        assertTrue(l.continueWatching()[0].isUpNext)
    }

    @Test fun watchingTheNextEpisodeReplacesUpNext() {
        val l = lib()
        l.saveResume(ResumePoint.upNext("e6", "8", "S10:E6", 2_001))
        l.saveResume(ResumePoint('e', "e6", "8", 600_000, 2_400_000, 3_000, "S10:E6"))
        val p = l.continueWatching().single()
        assertFalse(p.isUpNext)
        assertEquals(600_000, p.positionMs)
    }

    @Test fun aPlayedPointIsNeverUpNext() {
        assertFalse(ResumePoint('e', "e1", "8", 0, 2_400_000, 1, "S1:E1").isUpNext)
        assertFalse(ResumePoint('m', "m1", null, 0, 0, 1).isUpNext)
        assertTrue(ResumePoint.upNext("e1", "8", "S1:E1", 1).isUpNext)
    }

    private class MapKV : KeyValue {
        val m = HashMap<String, String>()
        override fun get(key: String) = m[key]
        override fun put(key: String, value: String) { m[key] = value }
    }

    @Test fun theLocalStoreKeepsUpNextToo() {
        val s = ResumeStore(MapKV(), "a")
        s.save(ResumePoint.upNext("e6", "8", "S10:E6", 2_001))
        s.save(ResumePoint('e', "e6", "8", 4_000, 2_400_000, 3_000, "S10:E6"))
        assertTrue(s.get('e', "e6")!!.isUpNext)
    }
}
