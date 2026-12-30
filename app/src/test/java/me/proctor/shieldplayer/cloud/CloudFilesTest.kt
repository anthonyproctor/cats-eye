package me.proctor.shieldplayer.cloud

import me.proctor.shieldplayer.sync.Backup
import me.proctor.shieldplayer.ErrorLog
import me.proctor.shieldplayer.sync.Json
import me.proctor.shieldplayer.sync.Record
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

private fun gz(s: String) = ByteArrayOutputStream().also { o -> GZIPOutputStream(o).use { it.write(s.toByteArray()) } }.toByteArray()
private fun ungz(b: ByteArray) = String(GZIPInputStream(b.inputStream()).readBytes())

/** Build spec 11.3: the files, and every fault at every step. */
class CloudFilesTest {
    private val now = 1_798_500_000_000L; private val h16 = "0123456789abcdef"
    private fun tv(records: List<Record>, marks: Map<String, Map<String, Mark>> = emptyMap()) = CloudFiles.Tv(h16, h16, 1, now, "1.50", records, marks)
    private fun ok(b: ByteArray) = (CloudFiles.readTv(b) as CloudFiles.Read.Ok).value
    private fun why(b: ByteArray) = (CloudFiles.readTv(b) as CloudFiles.Read.Skip).why
    private fun file(records: String = "[]", marks: String = "[]", more: String = "\"v\":1,\"min\":1") = gz("""{"f":"catseye-tv",$more,"home":"$h16","slot":"$h16","gen":1,"at":1,"records":$records,"marks":$marks}""")

    @Test fun thereAndBack() {
        val t = tv(listOf(Record("p/$SAM/fav/e:espn.us", "{\"name\":\"ESPN \\\"HD\\\" é\"}", now, "77aa01bc"), Record("p/$SAM/movies/m:t603", null, now, "77aa01bc")), mapOf("p/$SAM/watched/s:t1" to mapOf("s01e01" to Mark(now, true), "s01e02" to Mark(now, false))))
        val b = CloudFiles.tv(t)!!; val r = ok(b)
        assertEquals(t.records, r.records); assertEquals(t.marks, r.marks); assertEquals(h16, r.slot)
        // The shape written in the spec.
        assertTrue(ungz(b), """{"k":"p/$SAM/watched/s:t1","c":{"s01e01":[$now,1],"s01e02":[$now,0]}}""" in ungz(b) && """"min":1""" in ungz(b))
        val home = (CloudFiles.readHome(CloudFiles.home(CloudFiles.Home(h16, true, now, CloudFiles.hubMark("hubA")))) as CloudFiles.Read.Ok).value
        assertTrue(home.on); assertEquals(16, home.hub!!.length)
    }

    @Test fun onlyWhatBelongs() {
        val yes = listOf("profile/$SAM", "cfg/teams") + listOf("fav/x", "movies/x", "shows/x", "resume/x", "recent/x", "done/x", "cwhide/x", "home/hist/m:x", "favorder/list", "home/pins", "home/learned", "home/config", "lineup/rules", "lineup/hide", "lineup/show", "view/movies", "cfg/look", "cfg/layout", "cfg/sportsnow", "cfg/guidefilter").map { "p/$SAM/$it" }
        for (k in yes) assertNotNull(k, CloudFiles.clean(Record(k, "{}", now, "a")))
        for (k in listOf("cfg/eps/s:t1", "p/$SAM/eplist/s:t1", "cfg/other", "p/$SAM/cfg/keys", "pool", "logins/1", "p/$SAM/lineup/x", "p/$SAM/fav/", "p/../fav/x", "profile/a/b", "p/$SAM/fav/a\nb", "hub/x", "p/$SAM/watched/s:1")) assertNull(k, CloudFiles.clean(Record(k, "{}", now, "a")))
        assertEquals(CloudKind.MARKS, CloudKind.of("p/$SAM/seen/s:t1"))
    }

    @Test fun everyLimit() {
        fun rec(k: String, v: String = "{}") = "{\"k\":\"$k\",\"v\":${Json.str(v)},\"t\":$now,\"o\":\"a\"}"
        val good = rec("p/$SAM/fav/x")
        assertEquals("bad items are dropped, the rest is used", listOf("p/$SAM/fav/x"), ok(file("[" + listOf(good, rec("p/$SAM/fav/" + "k".repeat(600)), rec("p/$SAM/fav/y", "{\"a\":\"" + "v".repeat(16_400) + "\"}"), rec("p/$SAM/fav/z", "not json"), rec("p/$SAM/fav/z", "[1]"), "7", "{}", "{\"k\":\"p/$SAM/fav/q\",\"v\":5,\"t\":1,\"o\":\"a\"}", "{\"k\":\"p/$SAM/fav/q\",\"v\":\"{}\",\"t\":-1,\"o\":\"a\"}", "{\"k\":\"p/$SAM/fav/q\",\"v\":\"{}\",\"t\":1,\"o\":\"../x\"}").joinToString(",") + "]")).records.map { it.key })
        assertEquals("too many", why(file("[" + List(20_001) { "0" }.joinToString(",") + "]")))
        assertEquals("too big", why(gz(" ".repeat(7 * 1024 * 1024)))); assertTrue("a small file that opens into a huge one", gz(" ".repeat(7 * 1024 * 1024)).size < 20_000)
        assertEquals("too big", why(ByteArray(CloudFiles.MAX_PACKED + 1)))
        assertEquals("damaged", why(gz("[".repeat(5_000)))); assertEquals("damaged", why(gz("{\"f\":" + "[".repeat(200) + "]".repeat(200) + "}")))
        val whole = CloudFiles.tv(tv(List(50) { Record("p/$SAM/fav/$it", "{}", now, "a") }))!!
        for (n in listOf(0, 1, 9, whole.size / 2, whole.size - 1)) assertEquals("damaged", why(whole.copyOf(n)))
        assertEquals("damaged", why("<html>hello</html>".toByteArray())); assertEquals("not ours", why(gz("{\"f\":\"other\"}")))
        assertEquals(CloudFiles.Read.TooNew, CloudFiles.readTv(file(more = "\"v\":3,\"min\":2"))); assertNotNull("newer, but still readable", ok(file(more = "\"v\":3,\"min\":1,\"new\":{}")))
        assertEquals("odd marks are dropped", mapOf("s01e01" to Mark(5, true)), ok(file(marks = "[{\"k\":\"p/$SAM/watched/s\",\"c\":{\"s01e01\":[5,1],\"s01e02\":[5,7],\"x y\":[5,1],\"s01e03\":\"x\",\"s01e04\":[-1,1]}},{\"k\":\"p/$SAM/fav/s\",\"c\":{\"s01e01\":[5,1]}}]")).marks["p/$SAM/watched/s"]); assertEquals(1, ok(file(marks = "[{\"k\":\"p/$SAM/watched/s\",\"c\":{\"s01e01\":[5,1]}},{\"k\":\"p/$SAM/fav/s\",\"c\":{\"s01e01\":[5,1]}}]")).marks.size)
        assertNull("never writes what others would refuse", CloudFiles.tv(tv(List(20_001) { Record("p/$SAM/fav/$it", null, now, "a") })))
    }

    @Test fun aPersonTravelsWithoutThePinAndWithoutAnythingElse() {
        val r = CloudFiles.clean(Record("profile/$RILEY", "{\"name\":\"Riley\",\"pin\":\"abc123\",\"order\":5,\"color\":9,\"avatar\":\"cat\",\"password\":\"no\"}", now, "a"))!!
        assertEquals("{\"name\":\"Riley\",\"pin\":\"set\",\"order\":5,\"color\":9,\"avatar\":\"cat\"}", r.value)
        assertEquals("", Json.s(Json.parseObj(CloudFiles.clean(Record("profile/$RILEY", "{\"name\":\"Riley\"}", now, "a"))!!.value), "pin"))
    }

    // ---------------------------------------------------------------- the index on flash

    @Test fun theIndexSurvivesATornLine() {
        val dir = java.nio.file.Files.createTempDirectory("index").toFile()
        try {
            val f = CloudIndexFile(dir, compactEvery = 40); val x = CloudIndex()
            fun same(y: CloudIndex) { assertEquals(x.keys().associateWith { x.get(it) }, y.keys().associateWith { y.get(it) }); assertEquals(x.markKeys().associateWith { x.marks(it) }, y.markKeys().associateWith { y.marks(it) }); assertEquals(x.waiting(), y.waiting()); assertEquals(x.sinceFull(), y.sinceFull()); assertEquals(x.snapshot().toSet(), y.snapshot().toSet()) }
            for (i in 1..100) { x.noted(Record("p/$SAM/fav/${i % 30}", if (i % 4 == 0) null else "{\"n\":$i}", now + i, "a")); (if (i % 2 == 0) x.listHere("p/$SAM/watched/s:${i % 3}", setOf("s01e%02d".format(i % 9), "s02e01"), now + i) else x.listAtHub("p/$SAM/watched/s:${i % 3}", setOf("s01e%02d".format(i % 9), "s02e01"), if (i % 5 != 0) mapOf("s02e01" to Mark(now + i, true)) else emptyMap(), i % 3 == 0, now + i, true, now, now)); if (i == 50) x.sent(x.batch(true), true); f.flush(x); if (i % 10 == 0) same(CloudIndex().also { CloudIndexFile(dir).load(it) }) }
            val log = java.io.File(dir, "index.log"); log.appendText("{\"k\":\"p/$SAM/fav/1\",\"e\":[17")
            val y = CloudIndex(); val g = CloudIndexFile(dir); g.load(y); same(y)
            x.noted(Record("p/$SAM/fav/new", "{}", now, "a")); y.noted(Record("p/$SAM/fav/new", "{}", now, "a")); g.flush(y); same(CloudIndex().also { CloudIndexFile(dir).load(it) })
        } finally { dir.deleteRecursively() }
    }

    @Test fun deletesAreRememberedFor400Days() {
        val x = CloudIndex(); x.noted(Record("p/$SAM/fav/a", null, now, "a")); x.noted(Record("p/$SAM/fav/b", "{}", now, "a"))
        x.gc(now + 401 * DAY); assertNotNull("not sent yet", x.get("p/$SAM/fav/a"))
        x.sent(x.batch(false), false); x.gc(now + 399 * DAY); assertNotNull(x.get("p/$SAM/fav/a")); x.gc(now + 401 * DAY); assertNull(x.get("p/$SAM/fav/a")); assertNotNull(x.get("p/$SAM/fav/b"))
        // However many there are, a delete is never forgotten early. Only history that trims itself is, once no file could hold it.
        val y = CloudIndex(); repeat(20_100) { y.saw(Record("p/$SAM/fav/$it", null, now, "a")) }; y.saw(Record("p/$SAM/recent/r", null, now, "a")); y.gc(now + 189 * DAY); assertEquals(20_101, y.size()); y.gc(now + 191 * DAY); assertEquals(20_100, y.size()); assertNull(y.get("p/$SAM/recent/r"))
    }

    // ---------------------------------------------------------------- the order of things

    private fun two(hub: Boolean = false): Triple<House, Tv, Tv> { val h = House(withHub = hub); val a = h.tv("A"); val b = h.tv("B"); a.person(SAM, "Sam"); a.fav("n:1"); a.watch("s01e01"); a.connect(); a.check(); b.connect(); b.check(); a.check(); return Triple(h, a, b) }

    @Test fun aNewTvAndAQuietDay() {
        val (h, a, b) = two(); assertTrue(b.hasFav("n:1")); assertEquals(setOf("s01e01"), b.watched())
        assertEquals("a home and a full file each", listOf("full", "full", "home"), h.folder.files.values.map { it.name }.map { if (it == "home.json") "home" else it.substringAfterLast('-').substringBefore('.') }.sorted())
        val w = h.folder.writes; repeat(20) { h.t += 15 * MINUTE; a.check(); b.check() }; assertEquals("nothing changes, nothing is sent", w, h.folder.writes)
        a.drive.asked.clear(); a.check(); assertEquals("a check is one listing", listOf("list"), a.drive.asked)
        h.t += 8 * DAY; a.check(); assertEquals("the full file weekly", w + 1, h.folder.writes)
    }

    @Test fun whilePlayingOnlyTheSmallFile() {
        val (h, a, b) = two(); h.t += 9 * DAY; a.stop("m:1", 10); a.drive.asked.clear(); a.run.send()
        assertEquals(listOf("list", "ids", "create").minus("ids"), a.drive.asked.minus("ids")); assertFalse("read" in a.drive.asked); b.check(); assertEquals(10L, b.minutes("m:1"))
        a.drive.asked.clear(); a.run.send(); assertEquals("nothing new, not even a look", emptyList<String>(), a.drive.asked)
    }

    @Test fun after200ItemsTheyAreFolded() {
        val (h, a, b) = two(); repeat(150) { a.fav("n:x$it") }; a.check(); repeat(60) { a.fav("n:y$it") }; a.check()
        val f = h.folder.files.values.filter { a.book.slot in it.name }.associate { it.name.substringAfterLast('-') to (CloudFiles.readTv(it.body) as CloudFiles.Read.Ok).value }
        assertEquals("the full one has all", 212, f["full.json.gz"]!!.records.size); assertEquals("the small one starts again", 0, f["new.json.gz"]!!.records.size); assertEquals(0, a.index.sinceFull())
        b.check(); assertEquals(a.live(), b.live())
    }

    @Test fun nothingIsWrittenWithoutTheHome() {
        for (how in listOf("emptied", "stopped", "started over")) {
            val (h, a, b) = two(); val old = h.folder.files.values.first { it.name == "home.json" }
            when (how) { "emptied" -> h.folder.emptied(); "stopped" -> { h.folder.files.values.removeIf { it !== old }; old.body = CloudFiles.home(CloudFiles.Home(a.book.home, false, h.t, null)) }
                else -> { h.folder.emptied(); assertEquals(CloudRun.Result.GONE, a.check()); assertEquals(CloudRun.Result.OK, a.connect(again = true)); a.check() } }
            val w = h.folder.writes; b.fav("n:2"); h.t += HOUR
            assertEquals(how, CloudRun.Result.GONE, b.check()); assertEquals(CloudRun.Result.GONE, b.run.send()); b.restart(); assertEquals(CloudRun.Result.GONE, b.check()); assertEquals("$how: nothing sent", w, h.folder.writes); assertTrue("and nothing lost here", b.hasFav("n:1") && b.hasFav("n:2"))
            if (how == "stopped") assertEquals("a delete isn't undone by signing in", CloudRun.Result.GONE, b.connect())
            assertEquals(CloudRun.Result.OK, b.connect(again = true)); b.check(); assertEquals(1, h.folder.files.values.count { it.name == "home.json" })
        }
    }

    @Test fun aListingBehindDoesntLookLikeADelete() {
        val h = House(withHub = false); val a = h.tv("A"); a.person(SAM, "Sam"); a.connect()
        a.drive.fault = { if (it == "list") Fault.OLD_LIST else null } // home.json isn't in the list yet
        assertEquals(CloudRun.Result.OK, a.check()); assertFalse(a.book.gone)
    }

    @Test fun twoTvsConnectInTheSameSecond() {
        val h = House(withHub = false); val a = h.tv("A"); val b = h.tv("B"); a.person(SAM, "Sam"); a.fav("n:a"); b.person(SAM, "Sam"); b.fav("n:b")
        a.drive.fault = { if (it == "list") Fault.OLD_LIST else null }; b.drive.fault = a.drive.fault
        a.connect(); b.connect(); assertEquals(2, h.folder.files.values.count { it.name == "home.json" }); a.check(); b.check()
        a.drive.fault = { null }; b.drive.fault = { null }; h.settle(4)
        assertEquals("one home", 1, h.folder.files.values.count { it.name == "home.json" }); assertEquals(a.book.home, b.book.home); assertEquals(setOf("p/$SAM/fav/n:a", "p/$SAM/fav/n:b"), a.live().keys); assertEquals(a.live(), b.live())
    }

    @Test fun anotherVersionsFileStopsThisOne() {
        val (h, a, b) = two(); h.folder.stray("tv-${"e".repeat(16)}-full.json.gz", gz("{\"f\":\"catseye-tv\",\"v\":2,\"min\":2}")); val w = h.folder.writes
        a.fav("n:2"); assertEquals(CloudRun.Result.UPDATE, a.check()); assertEquals("nothing written over what it can't read", w, h.folder.writes); assertEquals(1, a.index.waiting()); assertNotNull(b)
    }

    @Test fun strangeFilesAndOldOnes() {
        val (h, a, _) = two(); val s = "d".repeat(16)
        h.folder.stray("notes.txt", "hello".toByteArray()); h.folder.stray("tv-$s-full.json.gz", "junk".toByteArray())
        val other = CloudFiles.tv(CloudFiles.Tv("9".repeat(16), "b".repeat(16), 1, h.t, "x", listOf(Record("p/$SAM/fav/n:theirs", "{}", h.t, "z")), emptyMap()))!!; h.folder.stray("tv-${"b".repeat(16)}-full.json.gz", other)
        val quiet = CloudFiles.tv(CloudFiles.Tv(a.book.home, "a".repeat(16), 1, h.t, "x", listOf(Record("p/$SAM/fav/n:silent", "{}", h.t, "z")), emptyMap()))!!; h.folder.stray("tv-${"a".repeat(16)}-full.json.gz", quiet); h.folder.files.values.last().modified = h.t - 181 * DAY
        assertEquals(CloudRun.Result.OK, a.check()); assertEquals(setOf("p/$SAM/fav/n:1"), a.live().keys); assertTrue("cloud file damaged" in a.logs)
        a.drive.asked.clear(); a.check(); assertEquals("each looked at once", listOf("list"), a.drive.asked)
    }

    /** Every fault at every call of a day in the life: connecting, checks, small files, folding. Then the app dies, and all is well after. */
    @Test fun everyFaultAtEveryStep() {
        var cases = 0; var most = 0
        for (hub in listOf(false, true)) for (f in Fault.entries) for (lateStore in listOf(false, true)) {
            var at = 0
            while (true) {
                val h = House(withHub = hub, seed = at + 1L); val a = h.tv("A"); val b = h.tv("B"); a.person(SAM, "Sam"); a.fav("n:1"); a.watch("s01e01"); a.hub(); b.hub(); a.connect(); a.check()
                b.fav("n:b"); b.watch("s01e02")
                var n = 0; var hit = false; b.drive.fault = { if (n++ == at) { hit = true; f } else null }
                // What the person does, then what the network does.
                val steps = listOf<Pair<() -> Unit, () -> Unit>>(
                    {} to { b.connect() }, {} to { b.check() },
                    { b.fav("n:c"); b.fav("n:1", false) } to { b.check() },
                    { a.fav("n:d") } to { a.check(); b.check() },
                    { repeat(201) { b.store.put("p/$SAM/movies/m:$it", "{}") }; b.notice() } to { b.check() },
                    { b.watch("s01e03") } to { b.run.send() })
                for ((act, net) in steps) {
                    h.t += MINUTE; val was = hit; val before = b.store.toJson(); b.notice()
                    act()
                    try { net() } catch (e: CloudError) { b.notice(); if (!b.book.connected) b.connect() }
                    // Killed there. The store on flash is up to date, or from before: then the person does it again.
                    if (hit && !was) { b.restart(if (lateStore) before else b.store.toJson()); if (lateStore) act() }
                }
                b.drive.fault = { null }; h.settle(5); val name = "$f at call $at, hub $hub, store late $lateStore"
                val want = listOf("n:b", "n:c", "n:d").map { "p/$SAM/fav/$it" }.toSet()
                assertEquals(name, want, a.live("fav").keys); assertEquals(name, want, b.live("fav").keys); assertEquals(name, 201, a.live("movies").size); assertEquals(name, a.live(), b.live())
                assertEquals(name, setOf("s01e01", "s01e02", "s01e03"), a.watched()); assertEquals(name, a.watched(), b.watched())
                assertEquals("$name: no file twice", h.folder.files.values.size, h.folder.files.values.map { it.name }.toSet().size); assertEquals(name, 1, h.folder.files.values.count { it.name == "home.json" })
                val w = h.folder.writes; h.settle(3); assertEquals("$name: at rest", w, h.folder.writes)
                cases++; most = maxOf(most, at)
                if (!hit) break
                at++
            }
        }
        println("every fault at every step: $cases cases, up to call ${most - 1}")
        assertTrue("$cases", cases > 300)
    }
}

/** Build spec 11.4: planted secrets, looked for in every byte sent and everywhere else one could end up. */
class CloudPrivacyTest {
    @Test fun nothingPrivateLeaves() {
        val plants = mapOf("login" to "pw-PLANTED-7Q2x", "user" to "user-PLANTED-k3", "pin" to "pinhash-PLANTED-9f", "tmdb" to "tmdb-PLANTED-11", "hub" to "hubsecret-PLANTED", "token" to "refresh-PLANTED-1", "email" to "samandriley@example.com")
        val h = House(withHub = false); val a = h.tv("A"); val vault = MemoryVault()
        vault.put(GoogleSignIn.REFRESH, plants.getValue("token")); vault.put(GoogleSignIn.ACCOUNT, plants.getValue("email"))
        a.person(RILEY, "Riley", pin = plants.getValue("pin")); a.connect()
        // Everything the store could ever hold beside the lists.
        for ((k, p) in listOf("pool" to "login", "logins/1" to "user", "cfg/keys" to "tmdb", "cfg/hub" to "hub", "cfg/eps/s:1" to "user", "p/$RILEY/eplist/s:1" to "user", "p/$RILEY/cfg/subs" to "login")) a.put(k, Json.obj("x" to plants[p]))
        a.put("profile/$RILEY", Json.obj("name" to "Riley", "pin" to plants["pin"], "order" to 1, "password" to plants["login"], "email" to plants["email"]))
        a.put("p/$RILEY/resume/m:1", "{\"kind\":\"m\",\"pos\":60000,\"prov\":\"0011223344\"}"); a.watch("s01e01", who = RILEY)
        for (f in listOf(Fault.FULL, Fault.SIGNED_OUT, Fault.OFFLINE)) { a.drive.fault = { if (it == "create") f else null }; runCatching { a.check() }.exceptionOrNull()?.let { ErrorLog.add("cloud", (it as CloudError).kind) } }
        a.drive.fault = { null }; a.check(); a.fav("n:x", who = RILEY); a.check(false)
        assertTrue(h.folder.sent.size >= 3)
        val out = h.folder.sent.map { (n, b) -> n to if (n.endsWith(".gz")) ungz(b) else String(b) }
        for ((what, p) in plants) {
            for ((n, s) in out) { assertFalse("$what in $n", p in s); assertFalse(p in n) }
            assertFalse("$what in the report", p in ErrorLog.report(mapOf("summary" to ErrorLog.all().lastOrNull()?.what))); assertFalse("$what in the log", a.logs.any { p in it })
            assertFalse("$what in the index", a.index.snapshot().any { p in it }); assertFalse("$what in the book", p in a.book.toJson())
        }
        assertTrue("the mark Resume needs stays", out.any { "0011223344" in it.second })
        assertFalse("this TV's own id isn't its name in the copy", a.id == a.book.slot)
        val backup = Backup.export(a.store, null, null).toString(); assertFalse("token in a backup", plants.getValue("token") in backup)
    }
}
