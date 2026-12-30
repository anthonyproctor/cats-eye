package me.proctor.shieldplayer.cloud

import me.proctor.shieldplayer.sync.Json
import me.proctor.shieldplayer.sync.Record
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random

/** Build spec 11.1: the worked examples of 6.4, the merge rules, and random runs. H is at home, W in Hawaii. */
class CloudMergeTest {
    private fun home(): Triple<House, Tv, Tv> {
        val h = House(); val H = h.tv("H"); val W = h.tv("W")
        H.person(SAM, "Sam"); H.hub(); W.hub(); H.connect(); W.connect(); H.check(); W.check(); H.check()
        return Triple(h, H, W)
    }

    @Test fun row1_theLaterActionWins() {
        val (h, H, W) = home()
        W.fav("e:espn.us"); W.check(); H.check(); H.hub(); assertTrue(H.hasFav("e:espn.us"))
        h.t += DAY; H.fav("e:espn.us", false); H.check(); W.check()
        assertFalse(W.hasFav("e:espn.us")); assertFalse(H.hasFav("e:espn.us"))
    }

    @Test fun row2_theNewestPlaceInAMovie_evenWhenHomeWasOff() {
        val (h, H, W) = home()
        H.stop("m:t603", 20); H.check(); H.hub()
        h.t += DAY; W.check(); W.stop("m:t603", 70); W.check()
        h.t += 7 * DAY; H.hub(); H.check(); H.hub()
        val other = h.tv("H2", drive = false); other.hub()
        assertEquals(listOf(70L, 70L, 70L), listOf(H, W, other).map { it.minutes("m:t603") })
    }

    @Test fun row3_bothSidesEpisodesAreKept() {
        val (h, H, W) = home()
        H.watch("s01e01"); H.hub(); H.check(); W.check()
        h.t += HOUR; W.watch("s01e02"); h.t += HOUR; H.watch("s01e03"); H.hub()
        W.check(); H.check(); H.hub(); W.check()
        val all = setOf("s01e01", "s01e02", "s01e03"); assertEquals(all, H.watched()); assertEquals(all, W.watched())
        val other = h.tv("H2", drive = false); other.hub(); assertEquals("and the hub has them", all, other.watched())
    }

    @Test fun row4_unwatchedStaysUnwatched() {
        val (h, H, W) = home()
        H.watch("s01e01"); H.watch("s01e02"); H.hub(); H.check(); W.check()
        h.t += DAY; H.watch("s01e02", false); H.hub(); H.check()
        h.t += DAY; W.watch("s01e03"); W.check(); H.check(); H.hub(); W.check()
        assertEquals(setOf("s01e01", "s01e03"), H.watched()); assertEquals(H.watched(), W.watched())
    }

    @Test fun row5_aHubThatNeverHadItDoesntTakeItAway() {
        val (h, H, W) = home(); val other = h.tv("H2", drive = false)
        H.watch("s01e01"); H.hub(); H.check(); W.check(); other.hub()
        h.t += HOUR; W.watch("s01e02"); W.check(); H.check(); assertEquals(setOf("s01e01", "s01e02"), H.watched())
        h.t += HOUR; other.watch("s01e03"); other.hub() // the hub's list is newer now, and has no e02
        // Another TV on Google might know better, so H waits a while for it, and then puts it back.
        repeat(6) { H.hub(); other.hub(); h.t += 15 * MINUTE; H.check(); W.check() }; H.hub(); other.hub()
        val all = setOf("s01e01", "s01e02", "s01e03"); assertEquals(all, H.watched()); assertEquals(all, other.watched())
    }

    @Test fun backFromATripAChangeMadeFirstLosesNothing() { // random run 426
        val (h, H, W) = home(); H.watch("s01e01"); H.watch("s01e08"); H.hub(); W.hub(); H.check(); W.check()
        h.t += DAY; H.watch("s01e05"); H.hub() // while W is away, and not in the copy yet
        h.t += DAY; W.watch("s01e08", false); W.hub(); H.hub(); W.hub()
        assertEquals(setOf("s01e01", "s01e05"), H.watched()); assertEquals(H.watched(), W.watched())
    }

    @Test fun row6_anOldFileBringsNothingBack() {
        val (h, H, W) = home()
        W.fav("n:old"); W.check(); H.check(); H.hub()
        h.t += DAY; H.fav("n:old", false); H.hub(); H.check() // W is off from here
        h.t += 41 * DAY; H.hub(); H.store.gc(); h.hub!!.gc(); H.store.gc()
        H.notice(); assertNull("the store has long forgotten it", H.store.get("p/$SAM/fav/n:old"))
        W.check(); H.check(); H.hub(); W.check()
        assertFalse(H.hasFav("n:old")); assertFalse(W.hasFav("n:old"))
    }

    @Test fun row7_anOldDeleteGoesNoFurther() {
        val (h, H, W) = home()
        W.fav("n:x"); W.fav("n:x", false); W.check()
        h.t += 45 * DAY; W.store.gc(); H.hub(); H.hub(); val before = H.sentToHub
        repeat(10) { h.t += DAY; H.check(); H.hub(); H.store.gc() }
        assertTrue("remembered", H.index.get("p/$SAM/fav/n:x")!!.dead); assertNull(H.store.get("p/$SAM/fav/n:x")); assertEquals("nothing to the hub", before, H.sentToHub)
    }

    @Test fun row8_aClockADayFast() {
        val h = House(); val H = h.tv("H"); val W = h.tv("W", skew = DAY)
        H.person(SAM, "Sam"); H.hub(); W.hub(); H.connect(); W.connect(); H.check(); W.check()
        W.fav("n:a"); assertEquals("stamped with the trusted time", h.t, W.store.get("p/$SAM/fav/n:a")!!.ts)
        W.check(); H.check(); assertTrue(H.hasFav("n:a"))
    }

    @Test fun row9_aPinIsNeverLost() {
        val h = House(withHub = false); val H = h.tv("H"); val W = h.tv("W")
        H.person(RILEY, "Riley", pin = "HASHHASH"); H.connect(); H.check(); W.connect(); W.check()
        fun pin(t: Tv) = Json.s(t.store.value("profile/$RILEY"), "pin")
        assertEquals("locked until a PIN is made here", "set", pin(W)); assertTrue(CloudMerge.locked(W.store.get("profile/$RILEY")!!))
        h.t += HOUR; W.person(RILEY, "Riley", pin = "set", color = 7); W.check(); H.check()
        assertEquals("H keeps its own PIN", "HASHHASH", pin(H)); assertEquals("without a hub the color is taken", 7L, Json.l(H.store.value("profile/$RILEY"), "color"))
        h.t += HOUR; W.person(RILEY, "Riley", pin = "OTHERHASH", color = 7); W.check(); H.check(); assertEquals("HASHHASH", pin(H))
        h.t += HOUR; H.person(RILEY, "Ri", pin = ""); H.check(); W.check(); assertEquals("an empty one takes nothing away", "OTHERHASH", pin(W)); assertEquals("Ri", Json.s(W.store.value("profile/$RILEY"), "name"))
    }

    @Test fun row9_atHomeTheHubDecidesAboutPeople() {
        val (h, H, W) = home(); val other = h.tv("H2", drive = false)
        H.person(RILEY, "Riley", pin = "HASHHASH", color = 1); H.hub(); other.hub(); H.check()
        // A TV without a hub writes a changed Riley into the copy.
        val far = Tv(h, "far", false, true, 0); far.connect(); far.check(); h.t += HOUR
        assertEquals("set", Json.s(far.store.value("profile/$RILEY"), "pin")); far.person(RILEY, "Riley", pin = "set", color = 9); far.person("ccccccccccc1", "Kim"); far.person("ccccccccccc2", "Lee", pin = "X"); far.fav("n:kim", who = "ccccccccccc1"); far.fav("n:lee", who = "ccccccccccc2"); far.check()
        H.check(); H.hub(); other.hub()
        for (tv in listOf(H, other)) { assertEquals("HASHHASH", Json.s(tv.store.value("profile/$RILEY"), "pin")); assertEquals(1L, Json.l(tv.store.value("profile/$RILEY"), "color")) }
        assertTrue("somebody new without a PIN is brought in", H.hasFav("n:kim", "ccccccccccc1")); assertNull("somebody new with one waits", H.store.get("profile/ccccccccccc2")); assertFalse(H.hasFav("n:lee", "ccccccccccc2"))
        assertEquals(setOf("ccccccccccc2"), H.book.waitingFor.toSet())
        // Lee is made at home later: the lists that waited arrive.
        H.person("ccccccccccc2", "Lee"); H.check(); assertTrue(H.hasFav("n:lee", "ccccccccccc2"))
        // And nobody the hub removed comes back.
        h.t += HOUR; H.put("profile/ccccccccccc1", null); H.hub(); h.t += HOUR; far.person("ccccccccccc1", "Kimmy"); far.check(); H.check(); assertTrue(H.store.get("profile/ccccccccccc1")!!.deleted)
        assertTrue(W.name.isNotEmpty())
    }

    @Test fun row10_meIsSam() {
        val h = House(withHub = false); val A = h.tv("A"); val B = h.tv("B")
        B.person("000000000001", "Me"); B.stop("m:t603", 10, "000000000001"); B.fav("n:mine", who = "000000000001"); B.watch("s01e09", who = "000000000001")
        h.t += 90 * DAY; A.person(SAM, "Sam"); A.stop("m:t603", 99); A.watch("s01e01"); A.connect(); A.check()
        h.t += DAY; B.book.people = People(mapOf("000000000001" to SAM)); B.connect(); B.check(); A.check()
        assertEquals("yesterday's wins", 99L, B.minutes("m:t603", "000000000001")); assertEquals(99L, A.minutes("m:t603"))
        assertTrue(A.hasFav("n:mine")); assertEquals(setOf("s01e01", "s01e09"), A.watched()); assertEquals(A.watched(), B.watched(who = "000000000001"))
        assertNull("no second person anywhere", A.store.get("profile/000000000001")); assertNull(B.store.get("profile/$SAM"))
    }

    @Test fun nobodyIsSentBeforeTheyreDecided() {
        val h = House(withHub = false); val B = h.tv("B")
        B.person("000000000001", "Me"); B.fav("n:mine", who = "000000000001"); B.book.people = People(undecided = setOf("000000000001")); B.connect(); B.check()
        assertTrue(h.folder.sent.none { (n, b) -> n != "home.json" && String(java.util.zip.GZIPInputStream(b.inputStream()).readBytes()).let { "mine" in it || "Me" in it } })
        assertTrue(runCatching { People(mapOf("a" to "x", "b" to "x")) }.isFailure)
    }

    @Test fun aRemovedPersonGoesEverywhere() {
        val h = House(withHub = false); val A = h.tv("A"); val B = h.tv("B")
        A.person(SAM, "Sam"); A.person(RILEY, "Riley"); A.fav("n:r", who = RILEY); A.watch("s01e01", who = RILEY); A.connect(); A.check(); B.connect(); B.check(); assertEquals(setOf("s01e01"), B.watched(who = RILEY))
        h.t += HOUR; A.store.live("p/$RILEY/").map { it.key }.plus("profile/$RILEY").forEach { A.put(it, null) }; A.check(); B.check(); h.t += HOUR; A.check(); B.check()
        for (t in listOf(A, B)) assertEquals("${t.name}", emptyList<String>(), t.store.all().filter { !it.deleted && RILEY in it.key }.map { it.key })
    }

    @Test fun theSameFileTwiceAndFilesInAnyOrder() {
        val R = Random(7)
        repeat(200) {
            val now = 1_798_500_000_000L
            val keys = (1..6).map { "p/$SAM/fav/n:$it" }
            val files = (1..4).map { f -> CloudFiles.Tv("0".repeat(16), "$f".repeat(16), 1, now, "x",
                keys.filter { R.nextBoolean() }.map { Record(it, if (R.nextInt(3) == 0) null else "{\"v\":${R.nextInt(3)}}", now - R.nextInt(4), "o${R.nextInt(2)}") } + Record("profile/$SAM", "{\"name\":\"Sam\",\"pin\":\"${if (R.nextBoolean()) "set" else ""}\"}", now, "o1"),
                mapOf("p/$SAM/watched/s:1" to (1..3).associate { "s01e0$it" to Mark(now - R.nextInt(3), R.nextBoolean()) })) }
            fun end(order: List<CloudFiles.Tv>, twice: Boolean): Triple<Any, Any, Any> {
                val x = CloudIndex(); val s = HashMap<String, Record>()
                repeat(if (twice) 2 else 1) {
                    val m = CloudMerge(x, s::get, People(), false, now); order.forEach { m.add(it.slot, it) }; val p = m.plan()
                    if (it == 1) { assertTrue("a second time changes nothing", p.merge.isEmpty()); assertTrue(p.marks.none { (k, v) -> x.sawMarks(k, v) }) }
                    p.saw.forEach { x.saw(it) }; p.marks.forEach { (k, v) -> x.sawMarks(k, v) }; p.merge.forEach { r -> s[r.key] = r }
                }
                assertEquals("reading never makes anything to send", 0, x.waiting())
                return Triple(s.toSortedMap(), x.keys().sorted().map { it to x.get(it) }, x.markKeys().map { it to x.marks(it).toSortedMap() })
            }
            val want = end(files, true); repeat(4) { assertEquals(want, end(files.shuffled(R), false)) }
        }
    }

    @Test fun theHubGetsAFewAtATime() {
        val h = House(); val H = h.tv("H"); H.person(SAM, "Sam"); H.hub(); H.connect(); H.check()
        val far = Tv(h, "far", false, true, 0); far.connect(); far.check(); repeat(900) { far.store.put("p/$SAM/movies/m:$it", "{\"title\":\"$it\"}") }; far.notice(); far.check()
        var most = 0; var rounds = 0
        while (H.live("movies").size < 900 && rounds < 20) { H.check(); most = maxOf(most, H.store.dirtyCount()); H.hub(); rounds++ }
        assertEquals(900, H.live("movies").size); assertTrue("$most", most <= 200); assertTrue("$rounds", rounds in 5..6)
    }

    @Test fun aHubsOlderAnswerIsPutRight() {
        // A TV that was off for two months gives the hub back a favorite removed since; the copy still knows it was removed.
        val h = House(); val H = h.tv("H"); val late = h.tv("late", drive = false)
        H.person(SAM, "Sam"); H.hub(); H.connect(); late.hub(); late.fav("n:gone"); late.hub(); H.hub(); H.check(); val old = late.store.get("p/$SAM/fav/n:gone")!!
        h.t += DAY; H.fav("n:gone", false); H.hub(); late.hub(); H.check()
        h.t += 45 * DAY; repeat(2) { late.hub(); H.hub() }; h.hub!!.gc(); H.store.gc(); late.store.gc(); H.notice(); assertNull(H.store.get(old.key))
        late.store.merge(listOf(old), markDirty = true); late.hub(); H.hub(); H.hub(); late.hub()
        assertFalse(H.hasFav("n:gone")); assertFalse(late.hasFav("n:gone"))
    }

    @Test fun aListTooLongForTheHubIsLeftAlone() {
        val (h, H, W) = home()
        val many = (1..1_200).map { "s%02de%04d".format(it % 40, it) }
        H.put("p/$SAM/watched/s:big", Json.obj("codes" to many.sorted())); H.check()
        val more = (1..1_200).map { "s%02de%04d".format(50 + it % 40, it) }
        h.t += HOUR; W.store.put("p/$SAM/watched/s:big", Json.obj("codes" to more.sorted())); W.notice(); W.check(); H.check()
        assertEquals("H's own list stays", many.toSet(), H.watched("s:big")); assertTrue("cloud list too long" in H.logs); assertEquals("the marks are all kept", 2_400, H.index.marks("p/$SAM/watched/s:big").size)
    }

    // ---------------------------------------------------------------- random runs

    private class End(val agree: Boolean, val back: List<String>, val lost: List<String>, val quiet: Boolean, val exact: Boolean, val writes: Int)

    /** [far]: how many TVs are away for the middle of it; [homeDrive]: every home TV has Google, not only the first. */
    private fun play(seed: Long, hub: Boolean, homeDrive: Boolean, steps: Int = 120): End {
        val R = Random(seed); val h = House(withHub = hub, seed = seed)
        val H1 = h.tv("H1"); val H2 = h.tv("H2", drive = homeDrive || !hub, skew = if (R.nextBoolean()) 40_000 else 0); val A = h.tv("A", skew = listOf(0L, HOUR, -DAY)[R.nextInt(3)])
        val all = listOf(H1, H2, A)
        H1.person(SAM, "Sam"); all.forEach { it.hub() }; all.filter { it.hasDrive }.forEach { it.connect(); it.check() }; h.settle(2)
        val favs = HashMap<String, Record>(); val marks = HashMap<String, Boolean>(); val ever = HashSet<String>()
        var away = false
        fun near(x: Tv) = !(away && x === A)
        repeat(steps) { step ->
            h.t += MINUTE + (R.nextDouble() * (if (step % 10 == 0) 3 * DAY else 6 * HOUR)).toLong()
            if (step == 20) away = true
            if (step == 90) away = false
            val x = all[R.nextInt(3)]
            if (R.nextInt(10) < 5) { val e = "s01e%02d".format(1 + R.nextInt(12)); val on = R.nextInt(10) < 8; if ((e in x.watched()) != on) { x.watch(e, on); marks[e] = on; if (!on) ever += e } }
            else {
                val k = "p/$SAM/" + if (R.nextBoolean()) "fav/n:${R.nextInt(10)}" else "resume/m:${R.nextInt(6)}"
                x.put(k, if (R.nextInt(10) < 6) "{\"v\":$step}" else null)
                favs[k] = x.store.get(k)!! // what was really done last, whatever the TV's clock said
            }
            // Home TVs keep up with each other between changes; the copy is reached now and then, by whoever is lucky.
            repeat(2) { all.filter(::near).forEach { it.hub() } }
            for (d in all) if (R.nextInt(10) < 5) { if (R.nextInt(6) == 0) { val at = R.nextInt(4); var n = 0; d.drive.fault = { if (n++ == at) Fault.entries[R.nextInt(Fault.entries.size)] else null } }; try { d.check(R.nextInt(4) > 0) } catch (e: CloudError) { d.notice() }; d.drive.fault = { null } }
            repeat(2) { all.filter(::near).forEach { it.hub() } }
            if (R.nextInt(20) == 0) { all.forEach { it.store.gc() }; h.hub?.gc() }
            if (R.nextInt(15) == 0) all[R.nextInt(3)].let { if (it.hasDrive) it.restart() }
        }
        h.settle(10)
        fun rest() = h.folder.writes.let { w -> repeat(5) { h.t += MINUTE; all.forEach { it.check(); it.hub() } }; h.folder.writes == w }
        val quiet = rest() || rest() // the week's full file may fall in the first five minutes, not in both
        val live = all.map { it.live("fav", "resume") }
        val want = favs.filterValues { !it.deleted }.mapValues { it.value.value }
        return End(live.toSet().size == 1 && all.map { it.watched() }.toSet().size == 1, favs.filter { (k, r) -> r.deleted && live.any { k in it } }.keys.toList(),
            marks.filter { (e, on) -> on && e !in ever && all.any { e !in it.watched() } }.keys.toList(), quiet, live.all { it == want }, h.folder.writes)
    }

    private fun many(what: String, seeds: IntRange, hub: Boolean, homeDrive: Boolean) {
        val r = seeds.associateWith { play(it.toLong(), hub, homeDrive) }
        println("$what: ${r.size} runs of 120 changes, ${r.values.count { !it.agree }} disagree, ${r.values.count { it.back.isNotEmpty() }} brought a deleted item back, ${r.values.count { it.lost.isNotEmpty() }} lost a watched mark, ${r.values.count { !it.quiet }} still sending at rest, ${r.values.count { !it.exact }} not exactly the last action; ${r.values.sumOf { it.writes } / r.size} saves a run")
        fun bad(f: (End) -> Boolean) = r.filterValues(f).keys.take(5)
        assertEquals("disagree", emptyList<Int>(), bad { !it.agree }.toList()); assertEquals("came back", emptyList<Int>(), bad { it.back.isNotEmpty() }.toList())
        assertEquals("lost", emptyList<Int>(), bad { it.lost.isNotEmpty() }.toList()); assertEquals("never rests", emptyList<Int>(), bad { !it.quiet }.toList()); assertEquals("exact", emptyList<Int>(), bad { !it.exact }.toList())
    }

    @Test fun randomRunsWithAHub() = many("three TVs and a hub, one home TV on Google", 1..600, hub = true, homeDrive = false)
    @Test fun randomRunsWithAHubAndEveryTvOnGoogle() = many("three TVs and a hub, all on Google", 1001..1600, hub = true, homeDrive = true)
    @Test fun randomRunsWithNoHub() = many("three TVs, no hub", 2001..2400, hub = false, homeDrive = true)
}
