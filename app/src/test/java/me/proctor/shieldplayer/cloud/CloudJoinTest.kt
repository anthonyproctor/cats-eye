package me.proctor.shieldplayer.cloud

import me.proctor.shieldplayer.sync.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 1.51: joining a hub, and a hub that changes, through the app's own [me.proctor.shieldplayer.sync.SyncClient.join] and
 * [CloudSync], on the hub built into the app and on the one that's installed in homes: no TV loses an item, an episode or a PIN.
 */
class CloudJoinTest {
    private val NEW = "999999999999"
    private fun onBothHubs(f: (what: String, make: (() -> Long) -> HomeHub) -> Unit) { f("built in") { BuiltIn(it) }; if (PythonHub.python != null) f("installed") { PythonHub(it) } else println("no Python with cryptography here") }
    private fun House.over() { tvs.forEach { it.sync.close() }; (hub as? AutoCloseable)?.close() }

    /** A and B share a copy, without a hub. H and P are on the household's hub, which has a Sam of its own, with a PIN; P isn't on Google. */
    private class Homes(make: (() -> Long) -> HomeHub, new: String, homeOnGoogle: Boolean) {
        val h = House(makeHub = make); val A = h.tv("A", joined = false); val B = h.tv("B", joined = false); val H = h.tv("H", drive = homeOnGoogle); val P = h.tv("P", drive = false)
        init {
            A.person(SAM, "Sam"); A.fav("n:1"); A.stop("m:1", 50); A.watch("s01e01"); A.watch("s01e02"); A.watch("s02e01", show = "s:t2"); A.connect(); A.check(); B.connect(); B.check(); B.fav("n:b"); B.check(); A.check()
            H.person(new, "Sam", pin = "REALHASH", color = 7); H.stop("m:1", 10, new); H.fav("n:h", who = new); H.watch("s01e03", who = new); H.hub(); P.hub(); if (homeOnGoogle) { H.connect(); H.check() }; h.t += DAY; B.restart()
        }
    }
    private fun pin(t: Tv, who: String) = Json.s(t.store.value("profile/$who"), "pin")
    private fun dead(t: Tv, who: String) = t.store.get("profile/$who")?.deleted != false

    /** Killed at every change the join makes to the store, with the store's last change kept on flash or not; then opened, asked again, and joined. */
    @Test fun killedAtEachLine() = onBothHubs { what, make ->
        for (google in listOf(false, true)) {
            val lines = Homes(make, NEW, google).let { j -> assertTrue(j.A.join(emptyMap())); j.h.over(); j.A.changesInJoin }; assertTrue("$lines", lines >= 5)
            for (at in 0..lines) for (kept in listOf(true, false)) {
                val name = "$what, household on Google $google, killed at change $at of $lines, kept $kept"; val j = Homes(make, NEW, google); val (h, A, B, H) = listOf(j.h, j.A, j.B, j.H).let { Four(j.h, j.A, j.B, j.H) }; val old = A.store.toJson(); val had = B.live()
                // 0: before the first change, with the join already written down.
                assertFalse(name, A.join(emptyMap(), dieAt = if (at == 0) -1 else at, before = { if (at == 0) { A.sync.hub.joinStarts(); throw Killed() } })); A.restart(if (kept) A.store.toJson() else A.flash ?: old)
                h.t += MINUTE; if (at % 2 == 0) A.check(); B.check() // Google may well be asked before anybody answers the question on the TV
                assertEquals("$name: nothing gone elsewhere", had, B.live().filterKeys { it in had }); assertTrue(name, B.watched().containsAll(setOf("s01e01", "s01e02"))); assertFalse(name, dead(B, SAM))
                assertTrue(A.join(emptyMap())); repeat(4) { h.t += HOUR; for (x in h.tvs) x.hub(); for (x in h.tvs) x.check() }
                assertTrue(name, B.live().keys.containsAll(had.keys) && B.hasFav("n:1") && !dead(B, SAM)); assertTrue(name, B.watched().containsAll(setOf("s01e01", "s01e02"))); assertEquals(name, setOf("s02e01"), B.watched("s:t2"))
                for (x in listOf(A, H, j.P)) { assertEquals("$name, ${x.name}", setOf("s01e01", "s01e02", "s01e03"), x.watched(who = NEW)); assertEquals("$name, ${x.name}", setOf("s02e01"), x.watched("s:t2", NEW)); assertEquals("$name, ${x.name}: the later place", 50L, x.minutes("m:1", NEW))
                    assertTrue("$name, ${x.name}", listOf("n:1", "n:b", "n:h").all { x.hasFav(it, NEW) }); assertEquals("$name, ${x.name}", "REALHASH", pin(x, NEW)); assertTrue("$name, ${x.name}: one Sam", dead(x, SAM)) }
                val w = h.folder.writes; repeat(3) { h.t += MINUTE; for (x in h.tvs) x.hub(); for (x in h.tvs) x.check() }; assertEquals("$name: at rest", w, h.folder.writes); h.over()
            }
        }
    }
    private data class Four(val h: House, val A: Tv, val B: Tv, val H: Tv)

    /** A question left open for a day, asked again, answered. Until then this TV's people are who they were, everywhere. */
    @Test fun aQuestionLeftOpen() = onBothHubs { what, make ->
        for (restart in listOf(false, true)) {
            val h = House(makeHub = make); val A = h.tv("A", joined = false); val B = h.tv("B", joined = false); val H = h.tv("H", drive = false); A.person(SAM, "Guest"); A.fav("n:1"); A.watch("s01e01"); A.connect(); A.check(); B.connect(); B.check(); H.person(NEW, "Pat", pin = "REALHASH"); H.watch("s01e09", who = NEW); H.hub(); val had = B.live()
            assertTrue(A.join(emptyMap(), ask = true)); if (restart) A.restart(); A.fav("n:2"); A.watch("s01e02"); h.t += DAY; A.check(); B.check(); assertTrue("$what $restart", B.live().keys.containsAll(had.keys) && B.hasFav("n:2")); assertEquals(setOf("s01e01", "s01e02"), B.watched()); assertFalse(dead(B, SAM))
            assertTrue(A.join(emptyMap(), ask = true)); assertTrue(A.join(mapOf(SAM to NEW))); repeat(3) { h.t += HOUR; A.hub(); H.hub(); A.check(); B.check() }
            for (x in listOf(A, H)) { assertEquals("$what $restart ${x.name}", setOf("s01e01", "s01e02", "s01e09"), x.watched(who = NEW)); assertEquals("REALHASH", pin(x, NEW)); assertTrue(x.hasFav("n:1", NEW) && x.hasFav("n:2", NEW)) }
            assertTrue(B.hasFav("n:1") && !dead(B, SAM)); assertEquals(setOf("s01e01", "s01e02", "s01e09"), B.watched()); h.over()
        }
    }

    /** The network goes in the middle, after the renaming: the join is finished later, and nothing is lost meanwhile. */
    @Test fun theHubGoesAwayInTheMiddle() = onBothHubs { what, make ->
        for (n in 1..3) {
            val j = Homes(make, NEW, false); val real = j.A.on!!; var left = n; val had = j.B.live()
            j.A.on = object : HomeHub by real { override fun call(method: String, path: String, body: String, headers: Map<String, String>) = if (path == "/v1/sync" && left-- == 0) throw java.io.IOException("gone") else real.call(method, path, body, headers) }
            val failed = runCatching { j.A.join(emptyMap()) }.exceptionOrNull(); assertTrue("$what $n $failed", failed is java.io.IOException || n > 2); j.h.t += HOUR; j.A.check(); j.B.check(); assertTrue(j.B.live().keys.containsAll(had.keys)); assertFalse(dead(j.B, SAM))
            j.A.join(emptyMap()); repeat(3) { j.h.t += HOUR; for (x in j.h.tvs) x.hub(); for (x in j.h.tvs) x.check() }; for (x in listOf(j.A, j.H)) { assertEquals(setOf("s01e01", "s01e02", "s01e03"), x.watched(who = NEW)); assertEquals("REALHASH", pin(x, NEW)) }; assertTrue(j.B.hasFav("n:1")); j.h.over()
        }
    }

    /** The hub's machine is replaced and set up from an old copy: a new id, this TV's key, old lists, no marks, a PIN from before it was changed. */
    @Test fun aHubFromAnOldCopyWithANewId() {
        for (python in listOf(false, true)) for (waiting in listOf(false, true)) { if (python && PythonHub.python == null) continue
            val h = House(makeHub = { if (python) PythonHub(it) else BuiltIn(it) }); val H = h.tv("H"); val H2 = h.tv("H2"); val P = h.tv("P", drive = false); val all = listOf(H, H2, P)
            H.person(SAM, "Sam", pin = "OLD"); H.fav("n:1"); H.fav("n:2"); H.watch("s01e01"); H.watch("s01e02"); all.forEach { it.hub() }; H.connect(); H2.connect(); h.settle(3); h.t += DAY
            val plain = { r: me.proctor.shieldplayer.sync.Record -> if (CloudKind.of(r.key) == CloudKind.MARKS) r.copy(value = Json.obj("codes" to Json.parseObj(r.value)!!["codes"])) else r }; val copy = P.store.all().map(plain)
            h.t += DAY; H.person(SAM, "Sam", pin = "NEWHASH"); H.fav("n:2", false); H.fav("n:3"); H.watch("s01e03"); H.watch("s01e01", false); P.hub(); H.hub(); H2.hub(); h.settle(3); h.t += DAY; if (waiting) H2.watch("s01e04")
            val hub2 = if (python) PythonHub({ h.t }, "hubNEW") else BuiltIn({ h.t }, "hubNEW"); for (x in all) { hub2.give(copy, x.creds); x.on = hub2 }
            repeat(4) { h.t += 15 * MINUTE; for (x in listOf(P, H2, H)) x.hub(); H.check(); H2.check() }; val want = setOf("s01e02", "s01e03") + if (waiting) setOf("s01e04") else emptySet()
            for (x in all) { val name = "${x.name}, installed hub $python, something waiting $waiting"; assertEquals(name, "hubNEW", x.creds!!.hubId); assertEquals(name, want, x.watched()); assertTrue(name, x.hasFav("n:1") && x.hasFav("n:3") && !x.hasFav("n:2")); assertEquals(name, "NEWHASH", pin(x, SAM)) }
            h.over(); (hub2 as? AutoCloseable)?.close()
        }
    }

    /** Somebody marks an episode in the very moment the hub's answer, with another room's, is on its way back. Both count. */
    @Test fun aPressWhileTheAnswerIsOnItsWay() = onBothHubs { what, make ->
        val h = House(makeHub = make); val H = h.tv("H"); val P = h.tv("P", drive = false); H.person(SAM, "Sam"); H.watch("s01e01"); H.hub(); P.hub(); H.connect(); H.check(); h.settle(2); h.t += HOUR
        P.watch("s01e02"); P.hub(); h.t += MINUTE; val real = H.on!!; var once = true; H.on = object : HomeHub by real { override fun call(method: String, path: String, body: String, headers: Map<String, String>) = real.call(method, path, body, headers).also { if (path == "/v1/sync" && once) { once = false; h.t += 100; H.watch("s01e03") } } }
        H.fav("n:1"); H.hub(); repeat(2) { h.t += MINUTE; P.hub(); H.hub() }; assertEquals(what, listOf(setOf("s01e01", "s01e02", "s01e03"), setOf("s01e01", "s01e02", "s01e03")), listOf(H.watched(), P.watched())); h.over()
    }

    /** Or just before the request leaves, when it was already looked at whether a list is in it. */
    @Test fun aPressJustBeforeTheRequest() {
        val h = House(); val H = h.tv("H"); val P = h.tv("P", drive = false); H.person(SAM, "Sam"); H.watch("s01e01"); H.hub(); P.hub(); H.connect(); H.check(); h.settle(2); h.t += HOUR; P.watch("s01e02"); P.hub(); h.t += MINUTE
        H.onAsk = { H.onAsk = null; H.watch("s01e03") }; H.fav("n:1"); H.hub(); repeat(2) { h.t += MINUTE; P.hub(); H.hub() }; val all = setOf("s01e01", "s01e02", "s01e03"); assertEquals(listOf(all, all), listOf(H.watched(), P.watched())); h.over()
    }

    /** The hub is another one now, and this TV has nothing waiting: it hears what the new one knows before it gives it everything it has. */
    @Test fun aNewHubIsAskedFirst() {
        val h = House(); val H = h.tv("H"); val P = h.tv("P", drive = false); H.person(SAM, "Sam"); H.watch("s01e01"); H.hub(); P.hub(); H.connect(); H.check(); h.settle(2); val copy = P.store.all(); val new = BuiltIn({ h.t }, "hubNEW"); for (x in listOf(H, P)) new.give(copy, x.creds)
        h.t += HOUR; P.on = new; P.watch("s01e05"); P.hub(); h.t += HOUR; H.watch("s01e04"); H.hub(); assertEquals(0, H.store.dirtyCount()); H.on = new; repeat(2) { h.t += MINUTE; H.hub(); P.hub() }
        assertEquals(listOf(setOf("s01e01", "s01e04", "s01e05"), setOf("s01e01", "s01e04", "s01e05")), listOf(H, P).map { it.watched() }); h.over()
    }
}
