package me.proctor.shieldplayer.cloud

import me.proctor.shieldplayer.sync.Json
import me.proctor.shieldplayer.sync.Record
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random

/** The faults the independent review of 12/29/2026 found (its C1 to C9 and the rest), each as a test. */
class CloudHomeTest {
    private fun resume(tv: Tv) = tv.store.get("p/$SAM/resume/m:1")!!

    // ---------------------------------------------------------------- C2 and C3: clocks at home

    @Test fun aFastClockAtHomeUndoesNothing() {
        for (skew in listOf(0L, 100_000L, 50_000L, 20_000L, 3_000L, -40_000L, -100_000L)) for (gap in listOf(3_000L, 10_000L, 30_000L, 60_000L, 90_000L)) for (h2 in listOf(false, true)) {
            val h = House(); val H = h.tv("H", skew = skew); val H2 = h.tv("H2", drive = h2); val W = h.tv("W")
            H.person(SAM, "Sam"); H.hub(); H2.hub(); W.hub(); H.connect(); W.connect(); if (h2) H2.connect(); h.settle(3); h.t += DAY
            H.stop("m:1", 20); val first = h.t; H.hub(); H2.hub(); H.check()
            h.t = maxOf(h.t, first + gap); H2.stop("m:1", 90); H2.hub(); H.hub(); val name = "clock off ${skew / 1000} s, ${gap / 1000} s apart, second TV on Google $h2"
            repeat(4) { h.t += DAY; H.hub(); H2.hub(); H.check(); H2.check(); W.check() }
            assertEquals(name, listOf(90L, 90L, 90L), listOf(H, H2, W).map { it.minutes("m:1") }); assertEquals("$name: one time everywhere", setOf(resume(H2).ts), setOf(resume(H).ts, resume(W).ts, H.index.get(resume(H).key)!!.t))
        }
    }

    @Test fun aHubTvStampsByTheHubsTimeAndIsNeverCorrected() {
        val h = House(); val H = h.tv("H", skew = 100_000); H.person(SAM, "Sam"); H.hub()
        h.t += MINUTE; H.fav("n:1"); val r = H.store.get("p/$SAM/fav/n:1")!!; assertEquals(h.t, r.ts); H.hub(); assertEquals("the hub left it alone", r, H.store.get(r.key))
    }

    @Test fun writtenJustAfterOpening_beforeAnyAnswer() {
        val h = House(); val H = h.tv("H", skew = 100_000); val W = h.tv("W"); H.person(SAM, "Sam"); H.hub(); W.hub(); H.connect(); W.connect(); h.settle(2); h.t += DAY
        // The app opens, something changes at once, and Google answers before the hub does.
        H.restart(); val at = h.t; H.stop("m:1", 20); assertTrue(H.clock.holding); assertEquals("nothing to send yet", 0, H.index.waiting())
        h.t += 5_000; H.check(); assertEquals("moved to when it was", at, resume(H).ts); W.check(); assertEquals(at, resume(W).ts)
        H.hub(); assertEquals(at, resume(H).ts)
        // And with the hub first, which puts it right itself.
        h.t += HOUR; H.restart(); val later = h.t; H.stop("m:1", 30); h.t += 5_000; H.hub(); assertTrue("${resume(H).ts - later}", resume(H).ts - later in -2_000L..2_000L); assertFalse(H.clock.holding); H.check(); assertEquals(resume(H).ts, H.index.get(resume(H).key)!!.t)
    }

    @Test fun aRightTimeIsntMovedAfterARestart() { // random evening 200175
        val h = House(); val H = h.tv("H", skew = -53_000); val H2 = h.tv("H2"); H.person(SAM, "Sam"); H.hub(); H2.hub(); h.t += DAY
        H.stop("m:1", 20); val at = h.t; H.restart() // before it reached the hub
        h.t += 53_000; H2.stop("m:1", 90); H2.hub(); H.hub(); H2.hub(); assertEquals(listOf(90L, 90L), listOf(H, H2).map { it.minutes("m:1") })
        H.stop("m:2", 5); val then = h.t; H.restart(); H.hub(); assertEquals(then, H.store.get("p/$SAM/resume/m:2")!!.ts); assertTrue(at < then)
    }

    @Test fun twoPressesBeforeTheTimeIsKnown() { // random evening 502224
        for (restart in listOf(false, true)) {
            val h = House(); val H = h.tv("H", skew = 95_000); val W = h.tv("W"); H.person(SAM, "Sam"); H.hub(); W.hub(); H.connect(); W.connect(); h.settle(2); h.t += DAY
            H.restart(); H.watch("s01e05"); h.t += MINUTE; W.watch("s01e05"); W.check(); h.t += MINUTE; H.watch("s01e05", false); if (restart) H.restart()
            h.t += MINUTE; H.check(); W.check(); repeat(2) { H.hub(); W.hub() }; H.check(); W.check()
            assertEquals("watched, watched elsewhere, then taken back", listOf(emptySet<String>(), emptySet()), listOf(H.watched(), W.watched()))
        }
    }

    @Test fun theHubsTimeForThisTvsOwnItemIsTaken() {
        val x = CloudIndex(); val r = Record("p/$SAM/fav/n:1", "{}", 100_000, "me")
        x.noted(r, true); x.sent(x.batch(false), false)
        assertEquals(CloudIndex.Noted.NEW, x.noted(r.copy(ts = 40_000), true)); assertEquals(40_000L, x.get(r.key)!!.t); assertEquals("and sent again", 1, x.waiting())
        assertEquals("another TV's change in between wins now", CloudIndex.Noted.NEW, x.noted(Record(r.key, null, 60_000, "other")))
        x.noted(Record("k", "{}", 100_000, "other")); assertEquals("somebody else's time isn't ours to change", CloudIndex.Noted.SAME, x.noted(Record("k", "{}", 40_000, "other"))); assertEquals(100_000L, x.get("k")!!.t)
    }

    // ---------------------------------------------------------------- the second look: N1 to N4

    /** N2 and N3. One unwatch in each kind of trouble: right at once on the screen it was pressed on, and it stays right everywhere. */
    @Test fun nothingFlipsWhenMarksCantCome() {
        val writes = setOf("create", "update", "delete")
        for ((what, on, only) in listOf(Triple("storage full", "both", writes), Triple("sign-in ended", "H2", null), Triple("unreachable", "both", null), Triple("fine", "none", null))) for (by in listOf("H", "H2")) for (press in listOf(false, true)) {
            val h = House(); val H = h.tv("H"); val H2 = h.tv("H2"); H.person(SAM, "Sam"); H.watch("s01e01", !press); H.watch("s01e02"); H.hub(); H2.hub(); H.connect(); H2.connect(); h.settle(3); h.t += DAY; h.settle(2)
            for (x in listOf(H, H2)) if (on == "both" || on == x.name) x.drive.fault = { w -> if (only == null || w in only) (if (what == "storage full") Fault.FULL else if (what == "unreachable") Fault.OFFLINE else Fault.SIGNED_OUT) else null }
            h.t += HOUR; val p = if (by == "H") H else H2; p.watch("s01e01", press); val want = if (press) setOf("s01e01", "s01e02") else setOf("s01e02"); val sent = H.sentToHub + H2.sentToHub; val name = "$what, pressed on $by, $press"
            repeat(4 * 48) { h.t += 15 * MINUTE; for (x in listOf(H, H2)) { x.hub(); try { x.check() } catch (e: CloudError) { }; x.hub() }; if (it > 0) assertEquals("$name, after ${(it + 1) / 4.0} h", listOf(want, want), listOf(H.watched(), H2.watched())) }
            assertTrue("$name: ${H.sentToHub + H2.sentToHub - sent} to the hub", H.sentToHub + H2.sentToHub - sent <= 6)
        }
    }

    @Test fun turningItOff() {
        val h = House(); val H = h.tv("H"); val H2 = h.tv("H2"); H.person(SAM, "Sam"); H.watch("s01e01"); H.hub(); H2.hub(); H.connect(); H2.connect(); h.settle(3)
        H2.fav("n:last"); H2.turnOff(); assertFalse(H2.book.connected); H.check(); assertTrue("what waited went along", H.hasFav("n:last"))
        h.t += MINUTE; H2.watch("s01e02"); H2.hub(); H.hub(); val m = H.index.marks("p/$SAM/watched/s:t1").getValue("s01e02"); assertTrue("a plain list: stamped at once, with its time", m.on && h.t - m.t < 30_000)
        // On again: the same files.
        val hers = { h.folder.files.values.count { H2.book.slot in it.name } }; val n = hers()
        H2.hasDrive = true; H2.connect(); H2.check(); h.t += MINUTE; H2.check(); H.check(); assertEquals(n, hers()); assertEquals(H.watched(), H2.watched())
        // Google out of reach: it's off here all the same.
        H2.drive.fault = { Fault.OFFLINE }; H2.turnOff(); assertFalse(H2.book.connected); assertEquals("its own clock again", h.t + H2.skew, H2.clock.now())
    }

    /** Third review, M1: the hub is restored from an old copy, so its list knows less and carries no marks. Nothing is taken back for that. */
    @Test fun aHubRestoredFromAnOldCopyTakesNothingBack() {
        for (marksInOld in listOf(false, true)) {
            val h = House(); val H = h.tv("H"); val W = h.tv("W"); val k = "p/$SAM/watched/s:t1"; H.person(SAM, "Sam"); H.watch("s01e01"); H.watch("s01e09"); H.hub(); W.hub(); H.connect(); W.connect(); h.settle(2)
            val old = H.store.get(k)!!.let { if (marksInOld) it else it.copy(value = "{\"codes\":[\"s01e01\",\"s01e09\"]}") }; h.t += DAY
            for (i in 2..5) { h.t += HOUR; H.watch("s01e0$i"); H.hub(); H.check(); W.hub(); W.check() }; h.t += HOUR; H.watch("s01e09", false); h.settle(2); h.t += DAY
            val want = (1..5).map { "s01e0$it" }.toSet(); H.run.hubOffers(listOf(old.copy(origin = "ffff"))); assertEquals("marks in the old copy $marksInOld: right after", want, H.watched())
            H.notice(); repeat(6) { h.t += 15 * MINUTE; H.hub(); H.check(); W.hub(); W.check() }; assertEquals("later", listOf(want, want), listOf(H.watched(), W.watched()))
        }
    }

    @Test fun aSeenListThatIsntThereStaysThatWay() {
        // My Shows drops what was seen when a show is added before its episodes are known, and the first check then takes them all as the start. An empty list instead would make every episode "new".
        val h = House(); val H = h.tv("H"); val H2 = h.tv("H2"); H.person(SAM, "Sam"); val k = "p/$SAM/seen/s:t1"; H.put(k, "{\"codes\":[\"s01e01\"]}"); H.hub(); H2.hub(); H.connect(); H2.connect(); h.settle(3); h.t += HOUR
        H.put(k, null); assertTrue(H.store.get(k)!!.deleted); h.settle(3); assertTrue(H.store.get(k)!!.deleted && H2.store.get(k)!!.deleted)
        val far = Tv(h, "far", false, true, 0); far.connect(); far.check(); assertNull(far.store.value(k))
        h.t += HOUR; H2.put(k, "{\"codes\":[\"s01e01\",\"s01e02\"]}"); h.settle(3); assertEquals(2, (H.store.value(k)!!["codes"] as List<*>).size)
    }

    @Test fun aListCarriesItsMarks_andOtherTvsNeverMind() {
        val h = House(); val H = h.tv("H"); val H2 = h.tv("H2"); val plain = h.tv("plain", drive = false); H.person(SAM, "Sam"); H.watch("s01e01"); H.hub(); H2.hub(); plain.hub(); H.connect(); H2.connect(); h.settle(2)
        for (x in listOf(H, H2)) x.drive.fault = { Fault.OFFLINE } // the hub alone
        h.t += HOUR; H.watch("s01e02"); val at = h.t; H.hub(); H2.hub(); plain.hub(); val k = "p/$SAM/watched/s:t1"
        assertEquals(Mark(at, true), H2.index.marks(k)["s01e02"]); assertEquals(setOf("s01e01", "s01e02"), plain.watched())
        assertEquals("{\"codes\":[\"s01e01\",\"s01e02\"],\"marks\":{\"s01e02\":[$at,1],\"s01e01\":[${H.index.marks(k).getValue("s01e01").t},1]},\"all\":1}", plain.store.get(k)!!.value)
        h.t += HOUR; plain.watch("s01e01", false); val gone = h.t; plain.hub(); H.hub(); H2.hub(); assertEquals(setOf("s01e02"), H2.watched()); assertEquals(Mark(gone, false), H2.index.marks(k)["s01e01"])
        val sent = H.sentToHub + H2.sentToHub; repeat(20) { h.t += 15 * MINUTE; H.hub(); H2.hub(); plain.hub() }; assertTrue("and then it rests", H.sentToHub + H2.sentToHub - sent <= 2)
        // A long list keeps the newest marks, and never passes what the hub takes.
        H.put("p/$SAM/watched/s:long", Json.obj("codes" to (1..1_200).map { "s01e%04d".format(it) })); H.hub(); h.t += MINUTE; H.watch("s02e0001", show = "s:long"); H.hub(); H2.hub()
        val v = H2.store.get("p/$SAM/watched/s:long")!!.value!!; assertTrue("${v.length}", v.length in 15_000..16_000); assertTrue("\"marks\":{\"s02e0001\"" in v && "\"all\"" !in v); assertEquals(1_201, H2.watched("s:long").size)
    }

    /** N1. The app as it runs: presses on one thread, the engine on another, the hub on a third, and the time just becoming known. */
    @Test fun nothingWaitsForEverything() {
        val rounds = 300
        for (i in 1..rounds) {
            val t0 = 1_798_500_000_000L; val from = System.nanoTime(); val up = { (System.nanoTime() - from) / 1_000_000 }
            val clock = TrustedClock({ t0 + 90_000 + up() }, { up() }); val store = me.proctor.shieldplayer.sync.RecordStore("me", { clock.now() }); val index = CloudIndex(); val book = CloudBook(); val folder = FakeFolder({ t0 + up() }, i.toLong())
            val drive = FakeDrive(folder).also { it.onTime = { t -> clock.learn(t, TrustedClock.From.GOOGLE) } }
            val run = CloudRun(drive, StoreLists(store), index, book, clock, "t", "me", { true }, { index.snapshot(); book.toJson() }, { })
            fun put(k: String, v: String?) = synchronized(store) { store.put(k, v); run.changed(store.get(k)!!, true) } // hook 1: told inside the store's lock
            put("profile/$SAM", "{\"name\":\"Sam\",\"pin\":\"\",\"order\":1}"); for (k in 0 until 60) put("p/$SAM/fav/$k", "{}")
            val go = java.util.concurrent.CountDownLatch(1); val failed = java.util.concurrent.ConcurrentLinkedQueue<Throwable>()
            fun thread(f: () -> Unit) = Thread { go.await(); try { f() } catch (e: Throwable) { failed += e } }.apply { isDaemon = true; start() }
            val all = listOf(
                thread { for (k in 0 until 200) if (k % 3 == 0) put("p/$SAM/watched/s:${k % 5}", Json.obj("codes" to (0..k % 9).map { "s01e0$it" })) else put("p/$SAM/fav/${k % 60}", "{\"n\":$k}") },
                thread { run.connect("hub"); run.compare(); repeat(6) { run.settle(); run.check(); run.save() } },
                thread { repeat(30) { n -> clock.learn(t0 + up(), TrustedClock.From.HUB); run.settle()
                    val back = Record("p/$SAM/watched/s:${n % 5}", Json.obj("codes" to listOf("s01e01", "s02e0${n % 9}")), t0 + 100 + n, "other")
                    synchronized(store) { store.merge(listOf(back)).forEach { run.changed(it, false) } }; run.hubSays(listOf(back)); run.hubOffers(listOf(back))
                    run.hubHas(synchronized(store) { store.live("p/$SAM/watched/") }); run.settle() } },
                thread { repeat(100) { run.save() } })
            go.countDown(); val end = System.currentTimeMillis() + 2_000
            for (t in all) { t.join((end - System.currentTimeMillis()).coerceAtLeast(1)); assertFalse("round $i: stuck in ${t.stackTrace.take(6)}; locked together: ${java.lang.management.ManagementFactory.getThreadMXBean().findDeadlockedThreads()?.size ?: 0}", t.isAlive) }
            assertTrue("round $i: ${failed.map { it.toString() + it.stackTrace.take(4) }}", failed.isEmpty())
            // And nobody's press was lost or moved wrongly on the way.
            run.settle(); assertFalse(clock.holding); for (r in store.live("p/$SAM/fav/")) { assertTrue("round $i ${r.ts - t0}", r.ts - t0 in -3_000..5_000); assertEquals(r.ts, index.get(r.key)!!.t) }
            for (k in 0 until 5) assertEquals("round $i", run { val c = (Json.parseObj(store.get("p/$SAM/watched/s:$k")?.value)?.get("codes") as? List<*>)?.map { it as String }?.toSet().orEmpty(); index.wanted("p/$SAM/watched/s:$k", c) to c }.let { it.first }, (Json.parseObj(store.get("p/$SAM/watched/s:$k")?.value)?.get("codes") as? List<*>)?.toSet().orEmpty())
        }
    }

    /** N4. */
    @Test fun theBookIsSavedWhileACheckChangesIt() {
        val b = CloudBook(); val stop = java.util.concurrent.atomic.AtomicBoolean()
        val w = Thread { var i = 0; while (!stop.get()) { i++; b.read["f${i % 60}"] = "x"; b.homes["h${i % 9}"] = Triple("a", "b", true); b.waitingFor += "w${i % 40}"; b.later["l${i % 20}"] = 2; if (i % 50 == 0) { b.read.clear(); b.homes.clear(); b.waitingFor.clear(); b.later.clear() } } }.apply { isDaemon = true; start() }
        try { repeat(20_000) { b.toJson() } } finally { stop.set(true); w.join(2_000) }
        assertEquals("x", CloudBook.from(CloudBook().also { it.read["a"] = "x"; it.later["a"] = 5 }.toJson()).let { assertEquals(5L, it.later["a"]); it.read["a"] })
    }

    @Test fun theTeamsWaitWhileSomebodyIsUndecided() {
        val h = House(withHub = false); val A = h.tv("A"); val B = h.tv("B"); A.person(SAM, "Sam"); A.put("cfg/teams", "{\"teams\":[\"den\"]}"); A.connect(); A.check()
        B.person("000000000001", "Me"); B.put("cfg/teams", "{\"teams\":[\"nyg\"]}"); B.book.people = People(undecided = setOf("000000000001")); B.connect(); B.check(); A.check()
        assertTrue("A's stay A's", "den" in A.store.get("cfg/teams")!!.value!!); assertTrue("and B's B's", "nyg" in B.store.get("cfg/teams")!!.value!!)
        B.run.decided(People(mapOf("000000000001" to SAM))); B.check(); A.check(); assertEquals(A.store.get("cfg/teams")!!.value, B.store.get("cfg/teams")!!.value)
    }

    // ---------------------------------------------------------------- C1: joining a hub

    private val NEW = "999999999999"
    private class Joined(val h: House, val A: Tv, val B: Tv, val H: Tv)
    /** A and B share a copy without a hub; the hub is H's, and its Sam has another id. */
    private fun before(homeOnGoogle: Boolean = false): Joined {
        val h = House(); val A = h.tv("A", joined = false); val B = h.tv("B", joined = false); val H = h.tv("H", drive = homeOnGoogle)
        A.person(SAM, "Sam"); A.fav("n:1"); A.stop("m:1", 50); A.watch("s01e01"); A.connect(); A.check(); B.connect(); B.check(); H.person(NEW, "Sam"); H.stop("m:1", 10, NEW); H.fav("n:h", who = NEW); H.hub(); h.t += DAY
        return Joined(h, A, B, H)
    }

    @Test fun joiningAHubTakesNothingFromTheOtherTvs() {
        val j = before(); val h = j.h; val was = j.B.live()
        val at = j.A.store.get("p/$SAM/resume/m:1")!!.ts
        j.A.join(mapOf(SAM to NEW)); repeat(3) { h.t += HOUR; j.A.hub(); j.H.hub(); j.A.check(); j.B.check() }
        assertTrue("${j.B.live()}", j.B.live().entries.containsAll(was.entries)); assertEquals(setOf("s01e01"), j.B.watched()); assertFalse(j.B.store.get("profile/$SAM")!!.deleted)
        assertNull("no second Sam there", j.B.store.get("profile/$NEW")); assertTrue("and what the household had arrives", j.B.hasFav("n:h"))
        assertEquals("with its own time", at, j.A.store.get("p/$NEW/resume/m:1")!!.ts); assertEquals(50L, j.H.minutes("m:1", NEW))
        // Afterwards both ways still work, and a restart changes nothing.
        j.A.restart(); h.t += HOUR; j.H.fav("n:2", who = NEW); j.H.hub(); j.B.fav("n:3"); repeat(3) { h.t += HOUR; j.A.hub(); j.A.check(); j.B.check(); j.A.hub(); j.H.hub() }
        assertTrue(j.B.hasFav("n:2") && j.H.hasFav("n:3", NEW))
        val w = h.folder.writes; repeat(5) { h.t += MINUTE; j.A.hub(); j.A.check(); j.B.check() }; assertEquals("at rest", w, h.folder.writes)
    }

    @Test fun anOldPlaceDoesntBeatYesterdays_becauseOfAJoin() {
        val j = before(); j.h.t += 90 * DAY; j.H.stop("m:1", 99, NEW); j.H.hub(); j.h.t += DAY
        j.A.join(mapOf(SAM to NEW)); repeat(2) { j.h.t += HOUR; j.A.hub(); j.H.hub(); j.A.check(); j.B.check() }
        assertEquals(listOf(99L, 99L, 99L), listOf(j.A.minutes("m:1", NEW), j.H.minutes("m:1", NEW), j.B.minutes("m:1")))
    }

    @Test fun theAppClosesInTheMiddleOfAJoin() {
        val all = before().let { j -> j.A.join(mapOf(SAM to NEW)); j.A.changesInJoin }; assertTrue("$all", all >= 4) // the renaming itself is one step
        for (at in 1..all) for (saved in listOf(true, false)) { // the store itself is kept 400 ms after a change: or it was, or it wasn't
            val die = "killed at change $at of $all, kept $saved"; val j = before(); val was = j.B.live(); val old = j.A.store.toJson(); assertFalse(j.A.join(mapOf(SAM to NEW), dieAt = at)); j.A.joined = false; j.A.restart(if (saved) j.A.store.toJson() else j.A.flash ?: old)
            repeat(3) { j.h.t += HOUR; j.A.check(); j.B.check() }
            assertTrue(die, j.B.live().entries.containsAll(was.entries)); assertEquals(die, setOf("s01e01"), j.B.watched()); assertFalse(die, j.B.store.get("profile/$SAM")!!.deleted)
            // Whoever Sam is on this TV now.
            j.A.fav("n:after", who = if (j.A.store.get("p/$SAM/fav/n:1")?.deleted == false) SAM else NEW); j.A.check(); j.B.check(); assertTrue("$die: and still the same person;", j.B.hasFav("n:after"))
        }
    }

    @Test fun joiningAHouseThatIsInTheSameCopyAlready() {
        // The copy has both Sams: this TV goes on as the household's, and the old one stays for the TVs that still use it.
        val j = before(homeOnGoogle = true); j.H.connect(); j.H.check(); val was = j.B.live()
        j.A.check(); j.A.join(mapOf(SAM to NEW)); repeat(3) { j.h.t += HOUR; j.A.hub(); j.H.hub(); j.A.check(); j.H.check(); j.B.check() }
        assertTrue(j.B.live().entries.containsAll(was.entries)); assertFalse(j.B.store.get("profile/$SAM")!!.deleted)
        assertTrue(j.A.hasFav("n:1", NEW) && j.H.hasFav("n:1", NEW)); assertEquals(setOf("s01e01"), j.H.watched(who = NEW)); assertTrue("nobody twice at home", j.A.store.get("profile/$SAM")?.deleted != false)
    }

    @Test fun anEmptyMeThatAJoinDropsIsntDeletedElsewhere() {
        val h = House(); val A = h.tv("A", joined = false); val B = h.tv("B", joined = false); val H = h.tv("H", drive = false); H.person(SAM, "Sam"); H.hub()
        A.person("000000000001", "Me"); A.connect(); A.check(); B.connect(); B.check(); B.fav("n:b", who = "000000000001"); h.t += HOUR
        A.run.joinStarts(); A.store.delete("profile/000000000001"); A.notice(); A.run.joined(); repeat(3) { h.t += HOUR; A.check(); B.check() }
        assertFalse(B.store.get("profile/000000000001")!!.deleted); assertTrue(B.hasFav("n:b", "000000000001"))
    }

    @Test fun peopleAcrossAMove() {
        val none = { _: String -> false }; val p = People(mapOf("me" to "sam"), setOf("x"))
        assertEquals("sam", p.moved(mapOf("me" to "house"), none).cloud("house")); assertNull(p.moved(mapOf("me" to "house"), none).cloud("me"))
        val home = p.moved(mapOf("me" to "sam"), none); assertEquals("sam", home.cloud("sam")); assertNull(home.cloud("me")); assertEquals("sam", home.local("sam"))
        val both = p.moved(mapOf("me" to "house")) { it == "house" }; assertEquals("house", both.cloud("house")); assertNull(both.local("sam")); assertNull(both.cloud("me"))
        val nobodySaid = p.moved(mapOf("x" to "house"), none); assertEquals("house", nobodySaid.cloud("house")); assertNull(nobodySaid.cloud("x"))
    }

    // ---------------------------------------------------------------- C5 to C9 and the rest

    @Test fun episodeListsGoToTheHubAFewAtATime() {
        val h = House(); val H = h.tv("H"); H.person(SAM, "Sam"); H.hub(); H.connect(); H.check()
        val far = Tv(h, "far", false, true, 0); far.connect(); far.check(); for (i in 1..900) far.store.put("p/$SAM/watched/s:t$i", Json.obj("codes" to (1..20).map { "s01e%02d".format(it) })); far.notice(true); far.check(); H.mostAtOnce = 0
        repeat(8) { h.t += 15 * MINUTE; H.check(); H.hub() }
        assertEquals(900, H.live("watched").size); assertTrue("${H.mostAtOnce}", H.mostAtOnce <= 200)
    }

    @Test fun theHubsPersonReplacesALockedOne() {
        // A TV without a hub got Riley from the copy, locked, and changed a color; then it joins the hub that knows the PIN.
        val h = House(); val H = h.tv("H"); H.person(RILEY, "Riley", pin = "REALHASH", color = 1); H.hub(); H.connect(); H.check()
        val A = h.tv("A", joined = false); A.connect(); A.check(); assertTrue(CloudMerge.locked(A.store.get("profile/$RILEY")!!)); h.t += DAY; A.person(RILEY, "Riley", pin = "set", color = 7); A.check()
        A.join(emptyMap()); repeat(2) { A.hub(); H.hub(); A.check(); H.check() }
        for (t in listOf(A, H)) { assertEquals(t.name, "REALHASH", Json.s(t.store.value("profile/$RILEY"), "pin")); assertEquals(1L, Json.l(t.store.value("profile/$RILEY"), "color")) }
        // The same when it comes in an ordinary sync.
        A.store.merge(listOf(A.store.get("profile/$RILEY")!!.let { it.copy(value = CloudMerge.withPin(it.value!!, null).replace("REALHASH", "set"), ts = it.ts + 5) })); A.notice(); assertTrue(CloudMerge.locked(A.store.get("profile/$RILEY")!!))
        A.run.hubSays(listOf(H.store.get("profile/$RILEY")!!)); assertEquals("REALHASH", Json.s(A.store.value("profile/$RILEY"), "pin"))
    }

    @Test fun startingOverReplacesAHomeThatCantBeRead() {
        val h = House(withHub = false); val a = h.tv("A"); a.person(SAM, "Sam"); a.fav("n:1"); a.connect(); a.check()
        h.folder.stray("home.json", "junk".toByteArray()); assertEquals("a stray one stops nobody", CloudRun.Result.OK, a.check())
        val own = h.folder.files.getValue(a.book.homeFile); own.body = "junk".toByteArray(); val w = h.folder.writes; a.fav("n:2")
        assertTrue("its own can't be told: nothing is sent", runCatching { a.check() }.exceptionOrNull() is CloudError.Broken); assertEquals(w, h.folder.writes)
        val b = h.tv("B"); assertTrue("a new TV doesn't guess either", runCatching { b.connect() }.exceptionOrNull() is CloudError.Broken)
        assertEquals(CloudRun.Result.OK, a.connect(again = true)); assertEquals(CloudRun.Result.OK, a.check()); assertEquals(1, h.folder.files.values.count { it.name == "home.json" }); b.connect(); b.check(); assertEquals(a.live(), b.live())
    }

    @Test fun aPersonIsAlwaysInTheFullFile() {
        val h = House(withHub = false); val a = h.tv("A"); val b = h.tv("B"); a.person(SAM, "Sam"); a.connect(); a.check(); b.person(SAM, "Sam", pin = "BHASH"); h.t += HOUR; a.person(SAM, "Samuel"); a.check(); b.connect(); b.check(); h.t += 8 * DAY; b.check()
        val f = (CloudFiles.readTv(h.folder.files.getValue(b.book.fullId).body) as CloudFiles.Read.Ok).value
        val r = f.records.single { it.key == "profile/$SAM" }; assertEquals("Samuel", Json.s(Json.parseObj(r.value), "name")); assertEquals("set", Json.s(Json.parseObj(r.value), "pin")); assertEquals("BHASH", Json.s(b.store.value("profile/$SAM"), "pin"))
    }

    @Test fun aPersonTheHubHasDifferentlyIsStillInTheFullFile() {
        val h = House(); val H = h.tv("H", drive = false); val A = h.tv("A", joined = false); H.person(SAM, "Sam", color = 1); H.hub(); h.t += DAY; A.person(SAM, "Sam", color = 5); A.connect(); A.check()
        h.t += DAY; A.store.forget("profile/$SAM"); A.join(emptyMap()); h.t += 8 * DAY; A.check(); assertEquals("the hub's", 1L, Json.l(A.store.value("profile/$SAM"), "color"))
        val f = (CloudFiles.readTv(h.folder.files.getValue(A.book.fullId).body) as CloudFiles.Read.Ok).value; assertEquals(1, f.records.count { it.key == "profile/$SAM" })
        val B = h.tv("B", joined = false); B.connect(); B.check(); assertFalse(B.store.get("profile/$SAM")!!.deleted)
    }

    @Test fun tooMuchToSendIsSaidAndSmallChangesStillGo() {
        val h = House(withHub = false); val a = h.tv("A"); val b = h.tv("B"); a.person(SAM, "Sam"); a.fav("n:gone"); a.connect(); a.check(); b.connect(); b.check(); a.fav("n:gone", false); a.check()
        val R = Random(3); val noise = { n: Int -> String(CharArray(n) { 'a' + R.nextInt(26) }) }
        for (i in 1..300) a.store.put("p/$SAM/recent/n:$i", "{\"name\":\"${noise(6_000)}\"}"); a.notice(true); h.t += 8 * DAY
        assertEquals("history is left out first", CloudRun.Result.OK, a.check()); assertTrue("cloud file trimmed" in a.logs)
        assertTrue("never a delete", (CloudFiles.readTv(h.folder.files.getValue(a.book.fullId).body) as CloudFiles.Read.Ok).value.records.any { it.key == "p/$SAM/fav/n:gone" && it.deleted })
        for (i in 1..200) a.store.put("p/$SAM/view/$i", "{\"name\":\"${noise(12_000)}\"}"); a.notice(true); h.t += 8 * DAY; assertEquals(CloudRun.Result.TOO_BIG, a.check())
        for (i in 1..200) a.put("p/$SAM/view/$i", "{\"name\":\"${if (i < 100) noise(12_000) else ""}\"}")
        b.check(); assertFalse(b.hasFav("n:gone"))
        // The full one doesn't fit, but one small change since does.
        val c = House(withHub = false); val x = c.tv("X"); val y = c.tv("Y"); x.person(SAM, "Sam"); x.connect(); x.check(); y.connect(); y.check()
        for (n in 0 until 6) { for (i in 1..40) x.store.put("p/$SAM/view/$n-$i", "{\"name\":\"${noise(12_000)}\"}"); x.notice(true); x.check(false); x.index.sent(x.index.batch(false), full = true) }
        c.t += 8 * DAY; x.fav("n:small"); assertEquals(CloudRun.Result.TOO_BIG, x.check()); y.check(); assertTrue(y.hasFav("n:small"))
    }

    @Test fun oldSignInsLeaveNothingBehind() {
        val h = House(withHub = false); val a = h.tv("A"); val b = h.tv("B"); a.person(SAM, "Sam"); a.fav("n:1"); a.connect(); a.check(); a.fav("n:2"); a.check(); b.connect(); b.check(); val n = h.folder.files.size
        a.book.signedOut(); assertNull(a.check()); a.fav("n:3"); a.connect(); a.check(); b.check(); assertTrue(b.hasFav("n:3")); assertEquals("the same files again", n, h.folder.files.size)
        h.folder.stray("tv-${"e".repeat(16)}-full.json.gz", h.folder.files.getValue(a.book.fullId).body); val old = h.folder.files.keys.last(); repeat(30) { h.t += 7 * DAY; a.check(); b.check(); if (it == 25) assertTrue("ignored a while before it goes", old in h.folder.files) }
        h.t += 7 * DAY; a.check(); assertFalse(old in h.folder.files); assertEquals(n, h.folder.files.size)
    }

    @Test fun aHugeFileOfNothingIsRefusedBeforeItsBuilt() {
        fun gz(s: String) = java.io.ByteArrayOutputStream().also { o -> java.util.zip.GZIPOutputStream(o).use { it.write(s.toByteArray()) } }.toByteArray()
        for (one in listOf("{},", "[],", "{\"k\":1},", "0,", "\"\",")) for (where in listOf("records", "marks", "other")) {
            val f = gz("{\"f\":\"catseye-tv\",\"v\":1,\"min\":1,\"home\":\"0123456789abcdef\",\"slot\":\"0123456789abcdef\",\"$where\":[" + one.repeat((6 * 1024 * 1024 - 200) / one.length) + "0]}")
            val from = System.nanoTime(); assertEquals("$one in $where", "too many", (CloudFiles.readTv(f) as CloudFiles.Read.Skip).why); assertTrue(System.nanoTime() - from < 2_000_000_000)
        }
        // A real one at its limits still reads: brackets, commas and quotes inside values don't count.
        val now = 1_798_500_000_000L; val full = CloudFiles.Tv("0123456789abcdef", "0123456789abcdef", 1, now, "x", List(20_000) { Record("p/$SAM/fav/$it", if (it % 2 == 0) "{}" else null, now, "a") }, (0 until 1_000).associate { "p/$SAM/watched/$it" to (0 until 100).associate { c -> "s01e%02d".format(c) to Mark(now, true) } })
        val r = CloudFiles.readTv(assertNotNull(CloudFiles.tv(full)).let { CloudFiles.tv(full)!! }) as CloudFiles.Read.Ok; assertEquals(20_000, r.value.records.size); assertEquals(100_000, r.value.marks.values.sumOf { it.size })
        assertEquals(1, (CloudFiles.readTv(CloudFiles.tv(CloudFiles.Tv(full.home, full.slot, 1, now, "x", listOf(Record("p/$SAM/fav/a", "{\"n\":\"${"[{,\\\"".repeat(2_000)}\"}", now, "a")), emptyMap()))!!) as CloudFiles.Read.Ok).value.records.size)
    }
}
