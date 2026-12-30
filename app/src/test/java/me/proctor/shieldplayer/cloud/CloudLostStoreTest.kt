package me.proctor.shieldplayer.cloud

import me.proctor.shieldplayer.sync.Journal
import me.proctor.shieldplayer.sync.Json
import me.proctor.shieldplayer.sync.Record
import me.proctor.shieldplayer.sync.RecordStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Fourth review, D2: a TV whose lists are gone from flash, while what it remembers about Google isn't, gets them back from its own files, and never writes an emptier one over them. */
class CloudLostStoreTest {
    private val NOTHING = RecordStore("x").toJson()
    private val shows = setOf("s01e01", "s01e02")
    private fun inCopy(h: House) = h.folder.files.values.filter { CloudFiles.slotIn(it.name) != null }.flatMap { f -> (CloudFiles.readTv(f.body) as CloudFiles.Read.Ok).value.records.filter { "/fav/" in it.key } }.groupBy { it.key }.count { (_, l) -> !l.maxBy { it.ts }.deleted }
    /** Three favorites in the full file, two in the small one. */
    private fun one(h: House): Tv { val a = h.tv("a", joined = false); a.person(SAM, "Sam"); a.connect(); repeat(3) { a.fav("n$it") }; a.fav("gone"); a.watch("s01e01"); a.watch("s01e02"); a.check(); h.t += HOUR; a.fav("gone", false); a.fav("n3"); a.fav("n4"); a.stop("m:1", 20); a.check(false); h.t += HOUR; return a }

    @Test fun theOnlyTvGetsItsListsBack() {
        for (first in listOf("check", "a press", "playing", "eight days")) {
            val h = House(withHub = false); val a = one(h); assertEquals(5, inCopy(h)); a.restart(NOTHING); assertEquals(0, a.live().size)
            when (first) { "a press" -> { a.watch("s01e09"); a.fav("n9") }; "playing" -> { a.fav("n9"); a.run.send(); assertEquals("not a word before its own files are read", 5, inCopy(h)) }; "eight days" -> h.t += 8 * DAY }
            a.check(); val more = if (first == "a press" || first == "playing") 1 else 0
            assertEquals(first, 5 + more, a.live("fav").size); assertFalse(a.hasFav("gone")); assertEquals(first, 20L, a.minutes("m:1")); assertEquals(first, shows + if (first == "a press") setOf("s01e09") else emptySet(), a.watched())
            h.t += 8 * DAY; a.check(); h.t += HOUR; a.check(); assertEquals(first, 5 + more, inCopy(h)); val b = h.tv("b", joined = false); b.connect(); b.check(); assertEquals("$first: a new TV", a.live(), b.live()); assertEquals(a.watched(), b.watched())
            val w = h.folder.writes; repeat(5) { h.t += MINUTE; a.check() }; assertEquals("at rest", w, h.folder.writes)
        }
    }

    /** Google out of reach at first, or its files half there: it goes on waiting, over restarts too. */
    @Test fun itWaitsUntilItsFilesCouldBeRead() {
        for (f in listOf(Fault.OFFLINE, Fault.CUT, Fault.OLD_READ, Fault.TIMED_OUT_AFTER)) {
            val h = House(withHub = false); val a = one(h); a.restart(NOTHING); a.person(SAM, "Sam"); a.drive.fault = { if (it == "read") f else null }; repeat(3) { h.t += 8 * DAY; runCatching { a.check() } }; assertEquals("$f", 5, inCopy(h)); a.restart(); runCatching { a.check() }; assertEquals("$f, restarted", 5, inCopy(h))
            a.drive.fault = { null }; a.check(); assertEquals("$f", 5, a.live("fav").size); a.check(); assertEquals(5, inCopy(h))
        }
        // Its files are gone as well: then there's nothing to wait for.
        val h = House(withHub = false); val a = one(h); a.restart(NOTHING); h.folder.files.values.removeAll { CloudFiles.slotIn(it.name) != null }; a.person(SAM, "Sam"); a.fav("n9"); a.check(); assertEquals(1, inCopy(h))
    }

    /** What was changed in the last seconds and never sent is lost with the store; what the copy has of it is older, and better than nothing. */
    @Test fun anUnsentChangeDoesntHideTheOlderOne() {
        val h = House(withHub = false); val a = one(h); a.stop("m:1", 40); a.restart(NOTHING); a.check(); assertEquals(20L, a.minutes("m:1")); h.t += HOUR; a.stop("m:1", 50); a.check(); val b = h.tv("b", joined = false); b.connect(); b.check(); assertEquals(50L, b.minutes("m:1"))
    }

    @Test fun withAHub() {
        for (before in listOf("the hub", "Google")) for (n in listOf(5, 450)) {
            val h = House(); val a = h.tv("a"); val p = h.tv("p", drive = false); a.person(SAM, "Sam", pin = "REALHASH"); repeat(n) { a.fav("n$it") }; a.watch("s01e01"); a.watch("s01e02"); a.hub(); p.hub(); a.connect(); a.check(); h.t += HOUR; a.check(); assertEquals(n, inCopy(h)); a.restart(NOTHING)
            if (before == "Google") a.check(); repeat(5) { h.t += 15 * MINUTE; a.hub(); a.check(); p.hub() }; h.t += 8 * DAY; a.check(); val name = "$before first, $n"
            assertEquals(name, n, a.live("fav").size); assertEquals(name, n, inCopy(h)); for (x in listOf(a, p)) { assertEquals(name, shows, x.watched()); assertEquals(name, "REALHASH", Json.s(x.store.value("profile/$SAM"), "pin")) }
        }
    }

    /** The same after an ordinary crash, where a second's worth is missing. */
    @Test fun aCrashBetweenTheTwoSaves() { val h = House(withHub = false); val a = one(h); val was = a.store.toJson(); a.fav("n5"); a.check(); a.restart(was); a.check(); assertTrue(a.hasFav("n5")); assertEquals(6, inCopy(h)); h.t += 8 * DAY; a.check(); assertEquals(6, inCopy(h)) }

    /** The whole store is written anew now and then: it's on flash before the old one goes. (The power cut itself can't be made here.) */
    @Test fun theStoreIsOnFlashBeforeItReplacesTheOldOne() {
        val src = listOf("src/main/java", "app/src/main/java").map { java.io.File(it, "me/proctor/shieldplayer/sync/Records.kt") }.first { it.isFile }.readText().substringAfter("fun compact(").substringBefore("\n    }"); assertTrue(src, src.indexOf("fd.sync()") in 1 until src.indexOf("renameTo"))
        val d = java.nio.file.Files.createTempDirectory("j").toFile(); val j = Journal(d, 3); val s = RecordStore("x", { 5 }); repeat(20) { s.put("k$it", "{}"); j.flush(s) }; val b = RecordStore("x"); Journal(d).load(b); assertEquals(s.all().toSet(), b.all().toSet<Record>()); d.deleteRecursively()
    }
}
