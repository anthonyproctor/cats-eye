package me.proctor.shieldplayer.cloud

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 1.51: the copy is ordinary files in the owner's Drive. They can put one in the bin, take it out again, or open it and change it. */
class CloudOwnersHandsTest {
    private fun two(h: House): Pair<Tv, Tv> { val a = h.tv("a", joined = false); a.person(SAM, "Sam"); a.connect(); a.fav("n1"); a.check(); val b = h.tv("b", joined = false); b.connect(); b.check(); b.fav("n2"); b.check(); a.check(); return a to b }
    private fun files(h: House, tv: Tv) = h.folder.files.values.filter { CloudFiles.slotIn(it.name) == tv.book.slot }
    private fun home(h: House) = h.folder.files.values.single { it.name == CloudFiles.HOME && !it.binned }

    /** All of it in the bin, or just the home file: deleted by the owner. Every TV keeps its lists, and none fills it again by itself. */
    @Test fun theBinIsADelete() {
        for (all in listOf(true, false)) {
            val h = House(withHub = false); val (a, b) = two(h); if (all) h.folder.files.values.forEach { it.binned = true } else home(h).binned = true
            for (t in listOf(a, b)) { h.t += MINUTE; assertEquals("all $all", CloudRun.Result.GONE, t.check()); assertFalse("nobody pressed Delete on a TV", t.run.deletedThere); assertTrue(t.hasFav("n1") && t.hasFav("n2")) }
            val w = h.folder.writes; a.fav("n3"); h.t += DAY; a.check(); b.check(); assertEquals("nothing is sent", w, h.folder.writes)
            assertEquals("until somebody says so", CloudRun.Result.OK, a.connect(again = true)); a.check(); assertEquals(CloudRun.Result.OK, b.connect()); b.check(); assertTrue(b.hasFav("n3"))
        }
    }

    /** One TV's files in the bin: nobody loses anything, and that TV makes them again. */
    @Test fun oneTvsFilesInTheBinAreMadeAgain() {
        val h = House(withHub = false); val (a, b) = two(h); files(h, a).forEach { it.binned = true }; h.t += MINUTE; b.check(); assertTrue(b.hasFav("n1"))
        a.fav("n5"); a.check(); h.t += 8 * DAY; a.check(); b.check(); assertTrue(b.hasFav("n5")); val c = h.tv("c", joined = false); c.connect(); c.check(); assertEquals(a.live(), c.live())
    }

    /** Changed by hand into nonsense: passed over, and never taken for an empty list. A home file nobody can read stops the TVs, with nothing sent. */
    @Test fun aFileChangedByHandEmptiesNothing() {
        for (body in listOf("", "hello", "{}", "[]", "{\"f\":\"catseye-tv\",\"v\":1,\"min\":1,\"records\":[]}").map { it.toByteArray() } + byteArrayOf(31, -117, 8, 0)) {
            val h = House(withHub = false); val (a, b) = two(h); val had = b.live(); files(h, a).forEach { it.body = body }; h.t += MINUTE; b.check(); assertEquals(had, b.live()); a.check(); assertEquals(had, a.live())
            home(h).body = body; h.t += MINUTE; val w = h.folder.writes; b.fav("n9"); assertTrue(runCatching { b.check() }.exceptionOrNull() is CloudError); assertEquals(w, h.folder.writes); assertTrue(b.hasFav("n1") && b.hasFav("n9"))
        }
    }
}
