package me.proctor.shieldplayer.cloud

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 1.51: Google Drive off for longer than a store keeps its delete marks (30 days), and on again. What somebody deleted meanwhile has
 * left no mark, and used to look like something the TV had lost, so the copy brought it back.
 */
class CloudLongOffTest {
    private val NOTHING = me.proctor.shieldplayer.sync.RecordStore("x").toJson()
    private fun on(a: Tv) { a.hasDrive = true; assertEquals(CloudRun.Result.OK, a.connect()); a.check() }
    private fun away(h: House, a: Tv, days: Int) { h.t += days * DAY; a.store.gc(); h.hub?.gc() }

    @Test fun whatWasDeletedWhileItWasOffStaysDeleted() {
        for (hub in listOf(true, false)) for (days in listOf(20, 29, 31, 40, 200)) {
            val n = "hub $hub, $days days"; val h = House(withHub = hub); val a = h.tv("a", joined = hub); val b = h.tv("b", joined = false)
            a.person(SAM, "Sam"); a.connect(); repeat(4) { a.fav("n$it") }; a.watch("s01e01", show = "s:gone"); a.watch("s01e01"); a.hub(); a.check(); b.connect(); b.check(); assertTrue(n, b.hasFav("n1"))
            a.turnOff(); h.t += HOUR; a.fav("n1", false); a.put("p/$SAM/watched/s:gone", null); a.hub(); a.hub(); away(h, a, days)
            on(a); a.hub(); a.check()
            assertFalse(n, a.hasFav("n1")); assertTrue(n, a.hasFav("n0")); assertEquals(n, setOf("s01e01"), a.watched()); assertEquals(n, emptySet<String>(), a.watched("s:gone")); assertEquals(n, 0L, a.book.lost)
            h.t += MINUTE; b.check(); assertFalse("$n: the other TV hears of it", b.hasFav("n1")); assertTrue(n, b.hasFav("n2")); assertEquals(n, emptySet<String>(), b.watched("s:gone"))
            a.restart(); a.check(); assertFalse("$n, after a restart", a.hasFav("n1")); val w = h.folder.writes; repeat(4) { h.t += MINUTE; a.check(); b.check() }; assertEquals("$n: at rest", w, h.folder.writes)
        }
    }

    /** Changed far away after this TV went off: that's later than any delete this TV can speak of, so it stays. */
    @Test fun somethingChangedElsewhereMeanwhileStays() {
        val h = House(withHub = false); val a = h.tv("a", joined = false); val b = h.tv("b", joined = false); a.person(SAM, "Sam"); a.connect(); a.stop("m:1", 10); a.check(); b.connect(); b.check()
        a.turnOff(); h.t += HOUR; a.put("p/$SAM/resume/m:1", null); h.t += 5 * DAY; b.stop("m:1", 50); b.check(); away(h, a, 40); b.fav("n9"); b.check(); on(a); assertEquals(50L, a.minutes("m:1"))
    }

    /** The store itself is gone, or as good as: then it's a loss, however long Drive was off, and the TV's own files bring it back. */
    @Test fun anEmptyStoreIsStillALoss() {
        for (little in listOf(false, true)) {
            val h = House(withHub = false); val a = h.tv("a", joined = false); a.person(SAM, "Sam"); a.connect(); repeat(30) { a.fav("n$it") }; a.check()
            a.turnOff(); away(h, a, 40); a.restart(NOTHING); if (little) { a.person("999999999999", "Me"); a.fav("x", who = "999999999999") }
            on(a); h.t += MINUTE; a.check(); assertEquals("a few new things: $little", 30, a.live("fav").count { "/$SAM/" in it.key })
        }
    }

    /** On all the time, or off for a short while: something missing is still a loss (a crash), as before. */
    @Test fun aCrashIsNotAnEditWhileItWasOn() {
        val h = House(withHub = false); val a = h.tv("a", joined = false); a.person(SAM, "Sam"); a.connect(); a.fav("n0"); a.check(); val was = a.store.toJson(); a.fav("n1"); a.check(); h.t += 40 * DAY; a.restart(was); a.check(); assertTrue(a.hasFav("n1"))
    }
}
