package me.proctor.shieldplayer.cloud

import me.proctor.shieldplayer.sync.RecordStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 1.51, from the review of the screens: turning Drive on again after something else changed, turning it on and failing, and files that went one by one. */
class CloudTurnOnTest {
    private val HOMEID = "999999999999"
    private fun home(h: House) { val o = RecordStore("home", { h.t }); o.put("profile/$HOMEID", "{\"name\":\"Sam\",\"pin\":\"\",\"order\":1}"); o.put("p/$HOMEID/fav/hubfav", "{}"); h.hub!!.give(o.all(), null) }
    private fun alone(vararg people: String = arrayOf(SAM)): Pair<House, Tv> { val h = House(withHub = false); val a = h.tv("a", joined = false); people.forEach { a.person(it, if (it == SAM) "Sam" else "Riley") }; a.sync.begin(); assertEquals(CloudSync.On.ON, a.sync.turnOn(null)); a.check(); return h to a }

    /** H1: Drive off, the TV joins a hub where Sam has another id, Drive on again. The renaming was read as Sam deleting everything, on every TV. */
    @Test fun aHubJoinedWhileItWasOff() {
        for (days in listOf(0, 40)) for (asked in listOf(false, true)) {
            val n = "$days days, asked $asked"; val h = House(); val a = h.tv("a", joined = false); val b = h.tv("b", joined = false); a.person(SAM, "Sam"); repeat(5) { a.fav("n$it") }; a.connect(); a.check(); b.connect(); b.check(); h.t += HOUR; b.fav("b1"); b.watch("s01e01"); b.check(); h.t += HOUR; a.check(); a.book.boundAccount = CloudSync.fingerprint("1")
            home(h); a.turnOff(); h.t += HOUR; a.join(emptyMap()); a.book.boundHub = ""; a.run.save(); a.hub(); h.t += days * DAY; a.store.gc(); h.hub!!.gc(); h.t += HOUR; b.fav("b2"); b.check(); a.hasDrive = true
            if (asked) { a.again(); assertEquals("$n: another hub than before is asked about", CloudSync.On.ASK_WHO, a.sync.turnOn(null)); val w = WhoIsWho(listOf(WhoIsWho.Here(HOMEID, "Sam", 1, 1)), CloudPeek.look(FakeDrive(h.folder), h.t)!!.people, a.book.people, hub = true); assertEquals(n, null, w.next(emptyMap())); assertEquals(CloudSync.On.ON, a.sync.turnOn(w.people(emptyMap()))) } else a.connect()
            repeat(3) { h.t += MINUTE; a.check(); a.hub(); b.check() }
            assertEquals("$n: the other TV keeps it all", setOf("n0", "n1", "n2", "n3", "n4", "b1", "b2", "hubfav"), b.live("fav").keys.map { it.substringAfterLast('/') }.toSet()); assertEquals(n, setOf("s01e01"), b.watched()); assertEquals("$n: one Sam", listOf("profile/$SAM"), b.store.live("profile/").map { it.key }); assertEquals(n, setOf("s01e01"), a.watched(who = HOMEID)); assertTrue(n, a.hasFav("b2", HOMEID))
        }
    }

    /** M1: signing in to a wrong account, with picks, and it fails: nothing of it stays. Riley went on being left out, without a word. */
    @Test fun aFailedTurnOnLeavesNothingBehind() {
        for (at in listOf("list", "ids", "create")) {
            val (h, a) = alone(SAM, RILEY); a.fav("n1"); a.fav("r1", who = RILEY); a.check(); val book = a.book.toJson(); val wrong = House(withHub = false)
            a.drive.elsewhere = wrong.folder; a.drive.id = "2"; a.drive.fault = { if (it == at) Fault.OFFLINE else null }; assertTrue(runCatching { a.sync.turnOn(People(left = setOf(RILEY)), true) }.exceptionOrNull() is CloudError); assertEquals("$at: the book is as it was", book, a.book.toJson())
            a.drive.elsewhere = null; a.drive.id = "1"; a.drive.fault = { null }; assertEquals(at, CloudSync.On.ON, a.sync.turnOn(null)); h.t += MINUTE; a.fav("r2", who = RILEY); a.fav("n2"); a.check(); val b = h.tv("b", joined = false); b.connect(); b.check(); assertTrue(at, b.hasFav("n2") && b.hasFav("r1", RILEY) && b.hasFav("r2", RILEY))
            assertEquals("one set of files", 2, h.folder.files.values.count { a.book.slot in it.name })
        }
        // Told to stop before it's done: the same.
        val (_, a) = alone(); val book = a.book.toJson(); assertTrue(runCatching { a.sync.turnOn(People(left = setOf(SAM))) { true } }.exceptionOrNull() is CloudError); assertEquals(book, a.book.toJson())
    }

    /** M3: the owner bins one of this TV's files. Nobody noticed for up to a week, and a new TV got next to nothing. */
    @Test fun aBinnedFileIsWrittenAgainAtOnce() {
        for (which in listOf("-full", "-new")) {
            val (h, a) = alone(); repeat(5) { a.fav("n$it") }; a.check(); h.t += HOUR; a.fav("x"); a.check(); h.folder.files.values.single { which in it.name }.binned = true; h.t += HOUR; a.check(quiet = false); a.check(); val c = h.tv("c", joined = false); c.connect(); c.check(); assertEquals(which, 6, c.live("fav").size); assertTrue("with everything in it", h.folder.files.values.any { !it.binned && it.name == CloudFiles.name(a.book.slot, true) })
            // A listing a step behind isn't a file that's gone.
            val w = h.folder.writes; a.drive.hide = { which in it }; h.t += MINUTE; a.check(); a.drive.hide = { false }; assertEquals("$which: still there", w, h.folder.writes)
        }
    }

    /** M4: the note that stops the others lands and its answer doesn't: this TV still knows it was deleting. And with Google's storage full, its own files make the room. */
    @Test fun deletingIsRememberedFirst() {
        val (h, a) = alone(); a.fav("n1"); a.check(); a.drive.fault = { if (it == "update") Fault.TIMED_OUT_AFTER else null }; assertTrue(runCatching { a.sync.deleteCopy() }.exceptionOrNull() is CloudError); a.drive.fault = { null }; assertTrue(a.book.deleting); assertEquals(CloudState.DELETING, a.sync.status.value.state); a.sync.deleteCopy(); assertEquals(1, h.folder.files.size)
        val (g, b) = alone(); b.fav("n1"); b.check(); b.drive.fault = { w -> if (w in setOf("create", "update") && g.folder.files.size > 1) Fault.FULL else null }; b.sync.deleteCopy(); assertEquals(listOf("home.json"), g.folder.files.values.map { it.name }); assertTrue("stopped" in String(g.folder.files.values.single().body))
    }

    /** L1: two TVs set up in the same seconds, each with a Sam of its own. The one that comes second asks. */
    @Test fun twoTvsAtOnce() {
        val h = House(withHub = false); val a = h.tv("a", joined = false); val b = h.tv("b", joined = false); a.person("aaaaaaaaaaaa", "Sam"); a.fav("a", who = "aaaaaaaaaaaa"); b.person("bbbbbbbbbbbb", "Sam"); b.fav("b", who = "bbbbbbbbbbbb"); a.sync.begin(); b.sync.begin()
        var once = true; b.drive.fault = { w -> if (w == "create" && once) { once = false; a.sync.turnOn(null); a.check() }; null }; assertEquals(CloudSync.On.ASK_WHO, b.sync.turnOn(null)); assertFalse(b.book.connected); assertEquals(1, h.folder.files.values.count { it.name == "home.json" })
        val w = WhoIsWho(listOf(WhoIsWho.Here("bbbbbbbbbbbb", "Sam", 1, 1)), CloudPeek.look(FakeDrive(h.folder), h.t)!!.people); assertEquals(CloudSync.On.ON, b.sync.turnOn(w.people(emptyMap()))); repeat(3) { h.t += MINUTE; b.check(); a.check() }; assertEquals("one Sam", 1, a.store.live("profile/").size); assertTrue(a.hasFav("b", "aaaaaaaaaaaa")); assertTrue(b.hasFav("a", "bbbbbbbbbbbb"))
    }

    /** L2: taken out of the wrong account: that one is forgotten, so the right one isn't greeted as a stranger. */
    @Test fun notMyAccountForgetsIt() { val (_, a) = alone(); assertNotEquals("", a.book.boundAccount); a.sync.deleteCopy(mark = false); assertEquals("", a.book.boundAccount) }

    /** M2: the made-up file of the 1.50 test, with or without this app's mark, is nobody's home and no list. */
    @Test fun theOldTestFileIsNothing() {
        val (h, a) = alone(); h.folder.stray("catseye-proof.json.gz", "{\"f\":\"catseye-proof\",\"n\":1}".toByteArray()); h.t += MINUTE; assertEquals(CloudRun.Result.OK, a.check()); val e = House(withHub = false); e.folder.stray("catseye-proof.json.gz", byteArrayOf(1)); assertEquals(CloudPeek.Home.NONE, CloudPeek.look(FakeDrive(e.folder), e.t)!!.home)
        val b = e.tv("b", joined = false); b.person(SAM, "Sam"); b.sync.begin(); assertEquals(CloudSync.On.ON, b.sync.turnOn(null))
    }
}
