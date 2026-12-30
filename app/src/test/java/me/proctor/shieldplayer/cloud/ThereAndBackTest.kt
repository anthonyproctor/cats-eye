package me.proctor.shieldplayer.cloud

import me.proctor.shieldplayer.sync.Profiles
import me.proctor.shieldplayer.sync.RecordStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 1.51, a fault shipped in 1.50.0: a TV that joins another household's hub and comes back took the person at home off every TV. Joining there gives Sam that home's id and
 * leaves delete marks under the old one, dated that day; back home the lists kept their own, older times (that was 1.50's), so the marks won. On both hubs, with Google Drive or without.
 */
class ThereAndBackTest {
    private val SAM2 = "999999999999"; private val RILEY2 = "888888888888"
    private fun person(name: String) = "{\"name\":\"$name\",\"pin\":\"\",\"order\":1}"
    private fun hubs(f: (String, House, HomeHub) -> Unit) {
        House().let { h -> f("built-in", h, BuiltIn({ h.t }, "hubB")) }
        if (PythonHub.python != null) { lateinit var h: House; h = House(makeHub = { PythonHub(it) }); PythonHub({ h.t }, "hubB").use { b -> (h.hub as PythonHub).use { f("installed", h, b) } } }
    }
    private fun away(h: House, b: HomeHub, vararg people: Pair<String, String>) { val o = RecordStore("bhome", { h.t - 5 * DAY }); for ((id, n) in people) { o.put("profile/$id", person(n)); o.put("p/$id/fav/theirs", "{}") }; b.give(o.all(), null) }
    /** False: the app was closed at change [die] to the store. */
    private fun Tv.go(to: HomeHub, die: Int = -1): Boolean { on = to; return join(mapOf(RILEY to "new"), dieAt = die).also { if (it) hub() } }

    @Test fun nobodyAtHomeIsDeleted() {
        for (two in listOf(false, true)) for (drive in listOf("never", "off", "on")) hubs { kind, h, b ->
            val n = "$kind, two people $two, Drive $drive"; val a = h.tv("a", drive = drive != "never"); val p = h.tv("p", drive = false); val g = h.tv("g", joined = false)
            a.person(SAM, "Sam"); repeat(5) { a.fav("n$it") }; a.watch("s01e01"); a.stop("m:1", 20); if (two) { a.person(RILEY, "Riley"); a.fav("r1", who = RILEY) }; a.hub(); p.hub(); if (drive != "never") { a.sync.begin(); a.sync.turnOn(null); a.check(); g.connect(); g.check() }
            if (drive == "off") a.turnOff(); h.t += DAY; away(h, b, *listOfNotNull(SAM2 to "Sam", if (two) RILEY2 to "Riley" else null).toTypedArray()); a.go(b); assertTrue(n, a.hasFav("n0", SAM2)); h.t += DAY
            // Real changes on the way: one taken off and one added there, one taken off at home meanwhile.
            a.fav("n1", false, SAM2); a.fav("new", who = SAM2); a.hub(); p.fav("n2", false); p.hub(); h.t += HOUR
            a.go(h.hub!!); repeat(3) { h.t += MINUTE; p.hub(); a.hub() }
            if (drive == "off") { a.hasDrive = true; a.again(); if (a.sync.turnOn(null) == CloudSync.On.ASK_WHO) { val w = WhoIsWho(a.store.live("profile/").map { WhoIsWho.Here(it.key.drop(8), if (it.key.endsWith(SAM)) "Sam" else "Riley", 1, 1) }, CloudPeek.look(FakeDrive(h.folder), h.t)!!.people, a.book.people, hub = true); assertEquals(n, CloudSync.On.ON, a.sync.turnOn(w.people(emptyMap()))) } }
            repeat(3) { h.t += MINUTE; a.check(); a.hub(); g.check(); p.hub() }
            val want = setOf("n0", "n3", "n4", "new", "theirs"); for (tv in listOfNotNull(a, p, g.takeIf { drive != "never" })) { val s = "$n: ${tv.name}"; assertEquals(s, want, tv.store.live("p/$SAM/fav/").map { it.key.substringAfterLast('/') }.toSet()); assertEquals(s, setOf("s01e01"), tv.watched()); assertEquals(s, 20L, tv.minutes("m:1")); assertEquals(s, if (two) 2 else 1, tv.store.live("profile/").size); if (two) assertTrue(s, tv.hasFav("r1", RILEY)) }
        }
    }

    /** There, back, there again and back: each home keeps its own. And a person who really was taken off at home meanwhile stays off. */
    @Test fun asOftenAsTheyLike() = hubs { n, h, b ->
        val a = h.tv("a", drive = false); val p = h.tv("p", drive = false); a.person(SAM, "Sam"); a.person(RILEY, "Riley"); repeat(3) { a.fav("n$it") }; a.fav("r1", who = RILEY); a.hub(); p.hub(); away(h, b, SAM2 to "Sam"); val q = h.tv("q", joined = false, drive = false); q.on = b; q.joined = true; q.join(emptyMap())
        repeat(3) { i -> h.t += DAY; a.go(b); a.fav("b$i", who = SAM2); a.hub(); h.t += HOUR; q.hub(); assertTrue("$n $i, away", q.hasFav("theirs", SAM2) && q.hasFav("b$i", SAM2) && q.hasFav("n0", SAM2)); if (i == 1) { p.put("p/$RILEY/fav/r1", null); p.put("profile/$RILEY", null); p.hub() }; assertTrue("nothing left that could travel", q.store.all().none { it.deleted && SAM in it.key }); h.t += DAY; a.go(h.hub!!); h.t += MINUTE; p.hub(); assertTrue("$n $i, home", p.hasFav("n0") && p.hasFav("n2") && p.hasFav("b$i")) }
        assertEquals("$n: Riley was taken off by somebody", listOf("profile/$SAM"), p.store.live("profile/").map { it.key }.filter { it != "profile/$RILEY2" })
    }

    /** What somebody really took off before leaving, and home hadn't heard yet, still goes. */
    @Test fun aRealDeleteFromBeforeStillCounts() = hubs { n, h, b ->
        val a = h.tv("a", drive = false); val p = h.tv("p", drive = false); a.person(SAM, "Sam"); repeat(3) { a.fav("n$it") }; a.hub(); p.hub(); h.t += HOUR; a.fav("n1", false); h.t += HOUR; away(h, b, SAM2 to "Sam"); a.go(b); h.t += DAY; a.go(h.hub!!); h.t += MINUTE; p.hub(); assertFalse(n, p.hasFav("n1")); assertTrue(n, p.hasFav("n0") && p.hasFav("n2"))
    }

    /** A TV that went away with 1.50.0 and is updated there: its store, and that hub, are full of such marks. Its own way home, and that of a TV that only heard them there. */
    @Test fun marksOf150AreHarmless() {
        for (forgot in listOf(false, true)) hubs { kind, h, b ->
            val n = "$kind, forgot $forgot"; val a = h.tv("a", drive = false); val p = h.tv("p", drive = false); a.person(SAM, "Sam"); a.person(RILEY, "Riley"); repeat(5) { a.fav("n$it") }; a.fav("r1", who = RILEY); a.watch("s01e01"); a.hub(); p.hub(); h.t += DAY
            away(h, b, SAM2 to "Sam", RILEY2 to "Riley"); a.on = b; a.oldJoin(mapOf(SAM to SAM2, RILEY to RILEY2)); assertTrue(n, a.store.get("profile/$SAM")!!.deleted)
            val d = h.tv("d", joined = false, drive = false); d.person(SAM2, "Sam"); d.on = b; d.join(emptyMap()); assertTrue("$n: heard there", d.store.get("p/$SAM/fav/n0")?.deleted == true)
            h.t += DAY; a.fav("n1", false, SAM2); a.hub(); p.fav("n2", false); p.hub(); h.t += HOUR; if (forgot) a.moved = emptyMap()
            d.go(h.hub!!); h.t += MINUTE; p.hub(); assertEquals("$n: the other TV", 2, p.store.live("profile/").size); assertTrue(n, p.hasFav("n0") && p.hasFav("n3") && p.hasFav("r1", RILEY) && !p.hasFav("n2"))
            a.go(h.hub!!); repeat(3) { h.t += MINUTE; p.hub(); a.hub(); d.hub() }
            for (tv in listOf(a, p, d)) { val s = "$n: ${tv.name}"; assertEquals(s, setOf(SAM, RILEY), tv.store.live("profile/").map { it.key.substringAfter('/') }.toSet()); assertTrue(s, listOf("n0", "n3", "n4").all { tv.hasFav(it) } && tv.hasFav("r1", RILEY) && !tv.hasFav("n2")); assertEquals(s, setOf("s01e01"), tv.watched()); if (!forgot) assertFalse(s, tv.hasFav("n1")) }
        }
    }

    /** Somebody taken off on this very TV, never renamed, and home hadn't heard yet: a new pairing with the same hub still says so. */
    @Test fun aPersonReallyTakenOffStillGoes() = hubs { n, h, _ ->
        val a = h.tv("a", drive = false); val p = h.tv("p", drive = false); a.person(SAM, "Sam"); a.person(RILEY, "Riley"); a.fav("r1", who = RILEY); a.hub(); p.hub(); h.t += HOUR; a.put("profile/$RILEY", null); h.t += HOUR; a.go(h.hub!!); h.t += MINUTE; p.hub(); assertEquals(n, listOf("profile/$SAM"), p.store.live("profile/").map { it.key })
    }

    /** Taken off as the app does it, with everything of theirs, one favorite of which somebody else has too. */
    @Test fun aPersonTakenOffWithTheirThingsStaysOff() = hubs { n, h, _ ->
        val a = h.tv("a", drive = false); val p = h.tv("p", drive = false); a.person(SAM, "Sam"); a.person(RILEY, "Riley"); a.fav("both"); a.fav("n0"); a.fav("both", who = RILEY); a.fav("r1", who = RILEY); a.hub(); p.hub(); h.t += HOUR
        Profiles(a.store).delete(RILEY); a.notice(true); h.t += HOUR; a.go(h.hub!!); repeat(2) { h.t += MINUTE; p.hub(); a.hub() }
        for (tv in listOf(a, p)) { assertEquals("$n: ${tv.name}", listOf("profile/$SAM"), tv.store.live("profile/").map { it.key }); assertTrue("$n: ${tv.name}", tv.hasFav("both") && tv.hasFav("n0") && !tv.hasFav("r1", RILEY)) }
    }

    /** 1.50 closed right after a renaming, so nobody remembers it, and then something was still written under the old id. */
    @Test fun aRenamingNobodyRemembersWithSomethingWrittenSince() = hubs { n, h, b ->
        val a = h.tv("a", drive = false); val p = h.tv("p", drive = false); a.person(SAM, "Sam"); repeat(4) { a.fav("n$it") }; a.hub(); p.hub(); h.t += DAY; away(h, b, SAM2 to "Sam"); a.on = b; a.oldJoin(mapOf(SAM to SAM2)); a.moved = emptyMap(); h.t += MINUTE; a.fav("late"); a.hub(); h.t += DAY
        a.go(h.hub!!); repeat(2) { h.t += MINUTE; p.hub(); a.hub() }
        for (tv in listOf(a, p)) { assertEquals("$n: ${tv.name}", listOf("profile/$SAM"), tv.store.live("profile/").map { it.key }); assertTrue("$n: ${tv.name}", listOf("n0", "n1", "n2", "n3", "late").all { tv.hasFav(it) }) }
    }

    /** Another TV of the other home took something off there: that stays there. What this TV took off comes along. */
    @Test fun anotherHomesDeletesStayThere() = hubs { n, h, b ->
        val a = h.tv("a", drive = false); val p = h.tv("p", drive = false); a.person(SAM, "Sam"); repeat(4) { a.fav("n$it") }; a.hub(); p.hub(); h.t += DAY; away(h, b, SAM2 to "Sam"); a.go(b); h.t += HOUR
        val q = h.tv("q", joined = false, drive = false); q.on = b; q.join(emptyMap()); q.fav("n1", false, SAM2); q.hub(); a.fav("n2", false, SAM2); a.hub(); assertFalse(n, a.hasFav("n1", SAM2)); h.t += DAY; a.go(h.hub!!); repeat(2) { h.t += MINUTE; p.hub(); a.hub() }
        for (tv in listOf(a, p)) { assertTrue("$n ${tv.name}", tv.hasFav("n0") && tv.hasFav("n1") && tv.hasFav("n3")); assertFalse("$n ${tv.name}", tv.hasFav("n2")) }
    }

    /** The app closed twice on the way home, at any change to the store, which was kept or wasn't, over the marks of 1.50. */
    @Test fun closedTwiceOnTheWayHome() {
        var died = 0
        for (first in 1..6) for (second in 1..6) for (kept in 0..3) for (old in listOf(true, false)) {
            val n = "closed at $first and $second, kept $kept, old $old"; val h = House(); val b = BuiltIn({ h.t }, "hubB"); val a = h.tv("a", drive = false); val p = h.tv("p", drive = false); a.person(SAM, "Sam"); a.person(RILEY, "Riley"); repeat(3) { a.fav("n$it") }; a.fav("r1", who = RILEY); a.hub(); p.hub(); h.t += DAY
            away(h, b, SAM2 to "Sam"); if (old) { a.on = b; a.oldJoin(mapOf(SAM to SAM2)) } else a.go(b); h.t += DAY
            for ((i, at) in listOf(first, second).withIndex()) { val was = a.store.toJson(); if (!a.go(h.hub!!, at)) { died++; a.restart(if (kept shr i and 1 == 1) a.store.toJson() else was) } }
            a.go(h.hub!!); repeat(2) { h.t += MINUTE; p.hub(); a.hub() }
            for (tv in listOf(a, p)) { assertEquals("$n: ${tv.name}", setOf(SAM, RILEY), tv.store.live("profile/").map { it.key.substringAfter('/') }.toSet()); assertTrue("$n: ${tv.name}", listOf("n0", "n1", "n2").all { tv.hasFav(it) } && tv.hasFav("r1", RILEY)) }
        }
        assertTrue("$died", died > 100)
    }

    /** Any number of visits, by 1.50 or by this version, with things taken off here and there and the app closed in the middle: only what somebody took off is gone. Sometimes Riley is taken off on this TV just before it pairs with home again. */
    @Test fun anyVisitsAtAll() {
        val r = java.util.Random(5); var kills = 0; var removed = 0
        repeat(1_500) { i ->
            val h = House(seed = i.toLong()); val b = BuiltIn({ h.t }, "hubB"); val old = r.nextBoolean(); val a = h.tv("a", drive = false); val p = h.tv("p", drive = false); val log = StringBuilder("run $i, old $old"); val off = HashSet<String>(); val all = (0..5).map { "n$it" }
            a.person(SAM, "Sam"); a.person(RILEY, "Riley"); all.forEach { a.fav(it) }; a.fav("r", who = RILEY); a.hub(); p.hub(); away(h, b, SAM2 to "Sam")
            fun visit(to: HomeHub, name: String) {
                if (old && to === b && r.nextBoolean()) { a.on = b; a.oldJoin(if (a.store.get("profile/$SAM")?.deleted == false) mapOf(SAM to SAM2) else emptyMap()); log.append(" 1.50->$name"); return }
                for (n in 1..2) if (r.nextInt(3) == 0) {
                    val was = a.store.toJson(); val at = 1 + r.nextInt(8); if (a.go(to, at)) { log.append(" ->$name"); return }
                    val keep = r.nextBoolean(); kills++; a.restart(if (keep) a.store.toJson() else was); log.append(" closed at $at kept $keep ->$name")
                }
                a.go(to); log.append(" ->$name")
            }
            repeat(1 + r.nextInt(3)) {
                h.t += DAY; visit(b, "B"); h.t += HOUR
                if (r.nextBoolean()) { val k = all[r.nextInt(6)]; val who = if (a.hasFav(k, SAM2)) SAM2 else SAM; if (a.hasFav(k, who)) { a.fav(k, false, who); off += k; log.append(" $k off at B") }; if (r.nextBoolean()) a.hub() }
                if (r.nextBoolean()) { val k = all[r.nextInt(6)]; if (p.hasFav(k)) { p.fav(k, false); p.hub(); off += k; log.append(" $k off at home") } }
                h.t += DAY; visit(h.hub!!, "home"); h.t += HOUR
                if (r.nextBoolean()) { val k = all[r.nextInt(6)]; if (a.hasFav(k)) { a.fav(k, false); off += k; log.append(" $k off here"); if (r.nextBoolean()) a.hub() } }
            }
            val riley = r.nextInt(4) != 0; if (!riley) { removed++; if (r.nextBoolean()) a.fav("r", false, RILEY); Profiles(a.store).delete(RILEY); a.notice(true); log.append(" Riley off"); a.go(h.hub!!) }
            repeat(3) { h.t += MINUTE; a.hub(); p.hub() }
            assertEquals("$log", if (riley) setOf(SAM, RILEY) else setOf(SAM), p.store.live("profile/").map { it.key.substringAfter('/') }.toSet())
            assertEquals("$log: gone, and nobody took it off", emptyList<String>(), all.filter { it !in off && !p.hasFav(it) }); if (riley) assertTrue("$log", p.hasFav("r", RILEY))
        }
        assertTrue("$kills, $removed", kills > 300 && removed > 200)
    }

    /** L1: the other TV's lists come a little later than its home. */
    @Test fun itWaitsForTheOtherTvsPeople() {
        val h = House(withHub = false); val a = h.tv("a", joined = false); val b = h.tv("b", joined = false); a.person("aaaaaaaaaaaa", "Sam"); b.person("bbbbbbbbbbbb", "Sam"); a.sync.begin(); b.sync.begin()
        var once = true; b.drive.fault = { w -> if (w == "create" && once) { once = false; a.sync.turnOn(null) }; null }; assertEquals(CloudSync.On.ASK_WHO, b.sync.turnOn(null))
        var waits = 0; val c = CloudPeek.lookWell(FakeDrive(h.folder), { h.t }) { waits++; h.t += 5_000; if (waits == 3) a.check() }!!
        assertEquals(listOf("Sam"), c.people.map { it.name }); assertEquals(3, waits)
        val e = House(withHub = false); val x = e.tv("x", joined = false); x.sync.begin(); x.sync.turnOn(null); waits = 0; assertTrue("not for ever", CloudPeek.lookWell(FakeDrive(e.folder), { e.t }) { waits++ }!!.people.isEmpty()); assertTrue("$waits", waits in 5..20)
        waits = 0; assertEquals("asked to stop", null, CloudPeek.lookWell(FakeDrive(e.folder), { e.t }, { waits > 1 }) { waits++ })
    }

    /** X2: the app closed at any line of a join, with Drive off; on again later. Nobody anywhere loses anything. */
    @Test fun closedInTheMiddleWithDriveOff() {
        var died = 0
        for (days in listOf(0, 40)) for (at in 1..14) {
            val h = House(); val a = h.tv("a", joined = false); val b = h.tv("b", joined = false); a.person(SAM, "Sam"); repeat(3) { a.fav("n$it") }; a.sync.begin(); a.sync.turnOn(null); a.check(); b.connect(); b.check(); h.t += HOUR; away(h, h.hub!!, SAM2 to "Sam"); a.turnOff(); h.t += HOUR
            if (a.join(emptyMap(), dieAt = at)) continue; died++; a.restart(); a.join(emptyMap()); a.hub(); h.t += days * DAY; a.store.gc(); h.t += HOUR; a.hasDrive = true; a.again(); assertEquals(CloudSync.On.ASK_WHO, a.sync.turnOn(null))
            val w = WhoIsWho(a.store.live("profile/").map { WhoIsWho.Here(it.key.drop(8), "Sam", 1, 1) }, CloudPeek.look(FakeDrive(h.folder), h.t)!!.people, a.book.people, hub = true); assertEquals(CloudSync.On.ON, a.sync.turnOn(w.people(emptyMap()))); repeat(4) { h.t += MINUTE; a.check(); a.hub(); b.check() }
            assertEquals("line $at, $days days", setOf("n0", "n1", "n2", "theirs"), b.live("fav").keys.map { it.substringAfterLast('/') }.toSet()); assertEquals("line $at", 1, b.store.live("profile/").size)
        }
        assertTrue("$died", died >= 6)
    }

    /** X3: cancelled once the copy had been made: no empty home is left in somebody's Drive. And the book never says connected without saying who and where. */
    @Test fun aCancelLeavesNoEmptyHome() {
        val h = House(withHub = false); val a = h.tv("a", joined = false); a.person(SAM, "Sam"); a.sync.begin(); assertTrue(runCatching { a.sync.turnOn(null) { true } }.exceptionOrNull() is CloudError); assertTrue("${h.folder.files.values.map { it.name }}", h.folder.files.isEmpty()); assertFalse(a.book.connected)
        val b = h.tv("b", joined = false); b.person(SAM, "Sam"); b.person(RILEY, "Riley"); b.sync.begin(); val books = ArrayList<CloudBook>(); b.onBook = { books += CloudBook.from(it) }; b.sync.turnOn(People(left = setOf(RILEY))); b.onBook = {}
        assertTrue(books.any { it.connected }); for (x in books.filter { it.connected }) assertTrue("who and where go with it", x.boundAccount.isNotEmpty() && RILEY in x.people.left)
        assertEquals("and the next one works", CloudSync.On.ASK_WHO, a.sync.turnOn(null))
    }
}
