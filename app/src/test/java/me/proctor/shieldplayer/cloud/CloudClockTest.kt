package me.proctor.shieldplayer.cloud

import me.proctor.shieldplayer.sync.Record
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Build spec 11.2. */
class CloudClockTest {
    private var real = 1_798_500_000_000L; private var skew = 0L; private var up = 0L
    private val c = TrustedClock({ real + skew }, { up })
    private fun pass(ms: Long) { real += ms; up += ms }

    @Test fun aSmallDifferenceIsLeftAlone() { skew = 1_900; c.learn(real, TrustedClock.From.GOOGLE); assertEquals("what a hub leaves alone", real + skew, c.now()); skew = 2_100; assertEquals(real, c.now()); skew = -2_100; assertEquals(real, c.now()) }

    @Test fun anHourFast() { skew = HOUR; assertEquals("nobody asked yet", real + HOUR, c.now()); assertNull(c.sure()); c.learn(real, TrustedClock.From.GOOGLE); assertEquals(real, c.now()); pass(3 * HOUR); assertEquals(real, c.now()); assertEquals(real, c.sure()) }

    @Test fun aDaySlow() { skew = -DAY; c.learn(real, TrustedClock.From.HUB); pass(MINUTE); assertEquals(real, c.now()) }

    @Test fun putRightHalfway() { skew = HOUR; c.learn(real, TrustedClock.From.GOOGLE); pass(HOUR); skew = 0; assertEquals(real, c.now()); pass(HOUR); skew = -2 * HOUR; assertEquals("and wrong again", real, c.now()) }

    @Test fun theHubWins() { c.learn(real + 10 * MINUTE, TrustedClock.From.HUB); c.learn(real, TrustedClock.From.GOOGLE); assertEquals(real + 10 * MINUTE, c.now()) }

    @Test fun aSlowAnswerDoesntReplaceAGoodOne() {
        skew = HOUR; c.learn(real, TrustedClock.From.HUB, took = 200); assertTrue(kotlin.math.abs(c.now() - real) <= 100); c.learn(real - 9_000, TrustedClock.From.HUB, took = 18_000); assertTrue(kotlin.math.abs(c.now() - real) <= 100)
        val d = TrustedClock({ real + skew }, { up }); d.learn(real - 9_000, TrustedClock.From.HUB, took = 18_000); assertEquals("but it's better than nothing", real, d.now())
    }

    @Test fun untaughtItsTheTvsOwnClock() { for (x in listOf(0L, HOUR, -DAY, -1_700_000_000_000L)) { skew = x; pass(MINUTE); assertEquals(real + x, c.now()) } }

    @Test fun anImpossibleAnswerIsIgnored() { c.learn(1_000, TrustedClock.From.GOOGLE); assertNull(c.sure()); assertEquals(real, c.now()) }

    /** Every way a clock can be wrong at the start and then put right, with and without the network fixing the TV's own first. */
    @Test fun whatWasWrittenBeforeTheTimeWasKnown() {
        for (wrong in listOf(-1_798_400_000_000L, -HOUR, -90_000L, 90_000L, HOUR)) for (fixedFirst in listOf(false, true)) {
            var w = wrong; val start = real; val c = TrustedClock({ real + w }, { up }); val s = me.proctor.shieldplayer.sync.RecordStore("a", { c.now() }); val lists = StoreLists(s)
            s.put("k", "{}"); assertTrue(c.hold(s.get("k")!!, true)); assertTrue(c.settle(s::get).isEmpty() && c.isHeld("k"))
            pass(MINUTE); if (fixedFirst) w = 0; pass(9 * MINUTE)
            c.learn(real, TrustedClock.From.GOOGLE); assertTrue(c.due); for ((a, b) in c.settle(s::get)) { if (a != b) assertTrue(lists.replace(a, b, false)); c.done(b) }
            assertEquals("off by $wrong, put right first $fixedFirst: ten minutes ago, as it was", start, s.get("k")!!.ts); assertFalse(c.holding)
        }
    }

    @Test fun theTimeBecomesKnownInTheMiddleOfAPress() {
        for (off in listOf(90_000L, -90_000L)) {
            skew = off; val c = TrustedClock({ real + skew }, { up }); val r = Record("k", "{}", c.now(), "me"); c.learn(real, TrustedClock.From.HUB) // stamped, then learned, then told
            assertTrue("$off", c.hold(r, true)); assertTrue(c.due); assertEquals(real, c.settle { r }.single().second.ts); c.done(r); assertFalse(c.hold(r.copy(ts = c.now()), true)); assertFalse("chosen on purpose", c.hold(r.copy(ts = real - HOUR), true))
        }
    }

    @Test fun theAppClosesBeforeTheTimeIsKnown() { // random evening 21815
        for (skew in listOf(98_000L, -98_000L, HOUR)) for (again in listOf(1, 2)) {
            val h = House(); val H = h.tv("H"); val W = h.tv("W", skew = skew); H.person(SAM, "Sam"); H.hub(); W.hub(); H.connect(); W.connect(); h.settle(2); h.t += DAY
            W.restart(); val at = h.t; W.stop("m:1", 20); repeat(again) { h.t += 30_000; W.restart() }; assertTrue(W.clock.holding); assertEquals(0, W.index.waiting())
            H.stop("m:1", 90); H.hub(); h.t += DAY; W.check(); H.check(); W.hub(); H.hub(); H.check(); W.check()
            assertEquals("off by $skew: the later one", listOf(90L, 90L), listOf(H, W).map { it.minutes("m:1") }); assertTrue(at > 0)
        }
        // The TV itself was started again: how far its clock is off now is all there is to go by.
        val a = TrustedClock({ real + HOUR }, { up + 5_000 }, boot = 1); val r = Record("k", "{}", a.now(), "me"); assertTrue(a.hold(r, true)); val was = real; pass(10 * MINUTE)
        val b = TrustedClock({ real + HOUR }, { 7 }, boot = 2); b.restore(a.save()); assertTrue(b.hold(r, false)); b.learn(real, TrustedClock.From.GOOGLE); assertEquals(was, b.settle { r }.single().second.ts)
    }

    @Test fun anImpossibleTimeFoundAfterARestart() {
        val h = House(withHub = false); val A = h.tv("A"); val B = h.tv("B"); B.person(SAM, "Sam"); B.fav("n:early"); B.fav("n:early", false); B.connect(); B.check(); A.connect(); A.check(); h.t += 40 * DAY
        A.store.gc(); A.notice(); val was = A.skew; A.skew = -h.t + 5_000; A.restart(); A.fav("n:early"); assertTrue(A.store.get("p/$SAM/fav/n:early")!!.ts < DAY)
        A.restart(); assertEquals("held, not taken away for an old delete", true, A.hasFav("n:early")); A.skew = was
        A.check(); B.check(); assertTrue(A.hasFav("n:early") && B.hasFav("n:early")); assertTrue(h.t - A.store.get("p/$SAM/fav/n:early")!!.ts < MINUTE)
    }

    /** Everything a household has is from before the day this engine was written. None of it may count as new when Drive is turned on. */
    @Test fun whatTheHouseholdHasAlreadyKeepsItsTime() {
        for (hub in listOf(true, false)) {
            val h = House(withHub = hub); val A = h.tv("A", drive = false); val B = h.tv("B", drive = false); val first = 1_795_912_000_000L // 28 November 2026, the app's first evening
            A.store.put("profile/$SAM", "{\"name\":\"Sam\",\"pin\":\"\",\"order\":1}", first); A.store.put("p/$SAM/resume/m:1", "{\"kind\":\"m\",\"pos\":600000}", first + DAY); A.store.put("p/$SAM/fav/n:1", "{}", first + 2 * DAY)
            A.store.put("cfg/teams", "{\"teams\":[\"nfl.den\"]}", 1_000_000_000_000L) // Teams.adopt dates the old default long ago on purpose
            A.hub(); B.hub(); B.store.merge(A.store.all(), markDirty = true); B.stop("m:1", 70); B.store.put("cfg/teams", "{\"teams\":[\"nhl.col\"]}", first + 5 * DAY); val was = A.store.all().toSet()
            for (x in listOf(A, B)) { x.hasDrive = true; x.connect(); x.check() }; assertFalse(A.clock.holding)
            if (!hub) assertEquals("read what B has, and nothing else moved", was.filterNot { "resume" in it.key || "teams" in it.key }.toSet(), A.store.all().filterNot { "resume" in it.key || "teams" in it.key }.toSet())
            h.settle(3); assertEquals("the later place", listOf(70L, 70L), listOf(A, B).map { it.minutes("m:1") }); assertEquals(first + 2 * DAY, A.store.get("p/$SAM/fav/n:1")!!.ts)
            assertEquals("the teams somebody picked", listOf(true, true), listOf(A, B).map { "nhl.col" in it.store.get("cfg/teams")!!.value!! })
        }
    }

    @Test fun nothingStampedBy1970IsSent() {
        val h = House(withHub = false); val A = h.tv("A", skew = -1_798_400_000_000L)
        A.person(SAM, "Sam"); assertEquals("held", 0, A.index.waiting()); assertTrue(A.clock.holding); A.connect(); A.check()
        val r = h.folder.files.values.first { "full" in it.name }.body.let { (CloudFiles.readTv(it) as CloudFiles.Read.Ok).value.records.single() }
        assertTrue("sent with a real time", kotlin.math.abs(r.ts - h.t) < MINUTE)
    }

    @Test fun aRecordFromTheFutureWaitsItsTurn() {
        val h = House(withHub = false); val A = h.tv("A"); val B = h.tv("B"); A.person(SAM, "Sam"); A.connect(); A.check(); B.connect(); h.settle()
        // Written by something that ignored all of this: a day ahead.
        val bad = CloudFiles.tv(CloudFiles.Tv(A.book.home, "f".repeat(16), 1, h.t, "x", listOf(Record("p/$SAM/fav/n:later", "{}", h.t + DAY, "zz")), mapOf("p/$SAM/watched/s:1" to mapOf("s01e01" to Mark(h.t + DAY, true)))))!!
        h.folder.stray("tv-${"f".repeat(16)}-full.json.gz", bad)
        A.drive.asked.clear(); val w = h.folder.writes; repeat(100) { h.t += MINUTE; A.check(); B.check() }
        assertEquals("and downloaded once", 1, A.drive.asked.count { it == "read" })
        assertEquals("100 checks, nothing sent", w, h.folder.writes); assertFalse(A.hasFav("n:later")); assertTrue(A.watched("s:1").isEmpty())
        h.t += DAY; A.check(); B.check(); assertTrue(A.hasFav("n:later") && B.hasFav("n:later")); assertEquals(setOf("s01e01"), A.watched("s:1"))
        assertEquals("with its own time", bad.let { (CloudFiles.readTv(it) as CloudFiles.Read.Ok).value.records.single().ts }, A.store.get("p/$SAM/fav/n:later")!!.ts); assertEquals(w, h.folder.writes)
    }
}
