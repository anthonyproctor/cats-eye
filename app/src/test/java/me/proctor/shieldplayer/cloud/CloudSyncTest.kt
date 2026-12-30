package me.proctor.shieldplayer.cloud

import me.proctor.shieldplayer.sync.DeviceCreds
import me.proctor.shieldplayer.sync.HubTransport
import me.proctor.shieldplayer.sync.Json
import me.proctor.shieldplayer.sync.Record
import me.proctor.shieldplayer.sync.RecordStore
import me.proctor.shieldplayer.sync.SyncClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** 1.51: the app's own runner ([CloudSync]): when it asks Google, what it says about it, and that nothing at home waits for it. */
class CloudSyncTest {
    // ---------------------------------------------------------------- when, and what it says: made-up time, stepped by hand

    private class Run(val h: House = House(withHub = false), val keep: Mem = Mem(), var hub: String? = null, start: Boolean = true) {
        class Mem : CloudSync.Kept { var index = emptyList<String>(); var book: String? = null; var writes = 0; override fun load(index: CloudIndex) = index.load(this.index.asSequence()); override fun save(index: CloudIndex) { this.index = index.snapshot() }; override fun book() = book; override fun book(json: String) { book = json; writes++ } }
        val clock = TrustedClock({ h.t }, { h.t - 1_000_000 }); val store = RecordStore("me", { clock.now() }); val drive = FakeDrive(h.folder); val pace = CloudPace({ h.t }, { 0.0 }); val logs = ArrayList<String>(); var shown = 0; var hubWoken = 0
        val s = CloudSync(store, clock, pace, keep, "t", object : CloudSync.Host { override val hubId get() = hub; override fun wakeSync() { hubWoken++ }; override fun listsChanged() { shown++ }; override fun keepStore() {}; override fun log(what: String) { logs += what } }) { f -> drive.onTime = { f(it, 0) }; drive }
        var pending: (() -> Unit)? = null
        init { s.later = { pending = it }; store.onChanged = s::changed; if (start) s.begin() }
        val state get() = s.status.value.state
        fun put(k: String, v: String? = "{}") { store.put("p/$SAM/$k", v); tidy() }
        fun tidy() { while (pending != null) { val f = pending!!; pending = null; f() } }
        /** The app runs for [ms], doing what's due when it's due; somebody presses something now and then. */
        fun go(ms: Long, touch: Boolean = true) { val end = h.t + ms; var n = 0; while (h.t < end) { if (touch) pace.touched(); val w = s.step(); tidy(); if (w > 0) h.t += minOf(w, end - h.t, 5 * MINUTE) else check(++n < 500) { "never waits" } } }
        fun person() { store.put("profile/$SAM", "{\"name\":\"Sam\",\"pin\":\"\",\"order\":1}"); tidy() }
    }

    @Test fun nothingBeforeHomeIsDrawn_andNothingInTheBackground() {
        val a = Run(); a.person(); assertEquals(CloudSync.On.ON, a.s.turnOn(null)); assertEquals("said only once it's saved", CloudState.SAVING, a.state); a.pace.homeDrawn(); a.go(MINUTE); assertEquals(CloudState.ON, a.state); assertTrue(a.s.status.value.lastOk > 0)
        val b = Run(a.h, a.keep, start = false).apply { store.load(a.store.toJson()); s.begin() }; b.go(HOUR); assertTrue("asked ${b.drive.asked}", b.drive.asked.isEmpty()); assertFalse("not even read from flash", "p/" in b.logs.toString())
        b.pace.homeDrawn(); b.go(4_900); assertTrue(b.drive.asked.isEmpty()); b.go(200); assertEquals("list", b.drive.asked.first()); assertEquals(CloudState.ON, b.state)
        b.pace.front(false); b.put("fav/n:1"); val n = b.drive.calls; b.go(6 * HOUR); assertEquals(n, b.drive.calls); b.pace.front(true); b.go(MINUTE); assertTrue(b.drive.calls > n)
        a.go(MINUTE); val m = a.drive.calls; a.go(40 * MINUTE, touch = false); val k = a.drive.calls; assertTrue(k > m); a.go(6 * HOUR, touch = false); assertEquals("nobody there: nothing", k, a.drive.calls)
    }

    /** A folder with somebody's home in it, or another account than before: nobody has said who is who, so nothing is sent. */
    @Test fun itAsksWhenItCantBeSure() {
        val a = Run(); a.person(); a.s.turnOn(null); a.pace.homeDrawn(); a.go(MINUTE)
        val b = Run(a.h); b.store.put("profile/me", "{\"name\":\"Me\",\"pin\":\"\"}"); val w = a.h.folder.writes; assertEquals(CloudSync.On.ASK_WHO, b.s.turnOn(null)); assertEquals(CloudState.ON, b.state); assertEquals(w, a.h.folder.writes)
        assertEquals(CloudSync.On.ON, b.s.turnOn(People(mapOf("me" to SAM)))); b.pace.homeDrawn(); b.go(MINUTE); assertEquals("the same account again: no question", CloudSync.On.ON, b.s.turnOn(null))
        assertTrue("the last thing first asked is the account", b.drive.asked.first() == "about")
    }

    /** "Me is Sam": the person in the copy keeps their name and color, however new this TV's "Me" is. This TV's PIN and lists stay. */
    @Test fun whoeverIsMatchedTakesTheNameInTheCopy() {
        val a = Run(); a.person(); a.s.turnOn(null); a.pace.homeDrawn(); a.go(MINUTE); val b = Run(a.h); b.h.t += HOUR; b.store.put("profile/me", "{\"name\":\"Me\",\"pin\":\"HASH\",\"color\":7}"); b.store.put("p/me/fav/n:1", "{}"); b.tidy()
        assertEquals(CloudSync.On.ON, b.s.turnOn(People(mapOf("me" to SAM)))); b.pace.homeDrawn(); b.go(MINUTE); a.go(20 * MINUTE)
        for ((r, k) in listOf(a to "profile/$SAM", b to "profile/me")) assertEquals("Sam", Json.s(r.store.value(k), "name")); assertEquals("HASH", Json.s(b.store.value("profile/me"), "pin")); assertFalse(a.store.get("p/$SAM/fav/n:1")!!.deleted)
        b.store.put("profile/me", "{\"name\":\"Samantha\",\"pin\":\"HASH\"}"); b.tidy(); b.go(MINUTE); a.go(20 * MINUTE); assertEquals("a later rename is one", "Samantha", Json.s(a.store.value("profile/$SAM"), "name"))
    }

    @Test fun whatGoesWrongIsSaidInItsOwnWords() {
        val a = Run(); a.person(); a.s.turnOn(null); a.pace.homeDrawn(); a.go(MINUTE)
        assertEquals(emptyList<String>(), a.logs); a.drive.fault = { Fault.OFFLINE }; a.put("fav/n:1"); a.go(31_000); assertEquals("one miss is nothing to talk about ${a.logs} ${a.drive.asked}", CloudState.ON, a.state); a.go(2 * MINUTE); assertEquals(CloudState.WAITING, a.state)
        val n = a.drive.calls; a.go(HOUR); assertTrue("backs off: ${a.drive.calls - n} in an hour", a.drive.calls - n in 5..8); a.drive.fault = { null }; a.go(11 * MINUTE); assertEquals(CloudState.ON, a.state); assertEquals(0, a.s.index.waiting())
        // Full: reading goes on, writing waits an hour.
        a.drive.fault = { w -> if (w in setOf("create", "update", "delete")) Fault.FULL else null }; a.put("fav/n:2"); a.go(MINUTE); assertEquals(CloudState.FULL, a.state); a.drive.asked.clear(); a.go(50 * MINUTE); assertEquals(CloudState.FULL, a.state); assertEquals("reads", listOf("list"), a.drive.asked.distinct()); a.drive.fault = { null }; a.pace.now(); a.go(1_000); assertEquals("Sync now", CloudState.ON, a.state); assertEquals(0, a.s.index.waiting())
        // The sign-in ended: not another word to Google until somebody signs in again.
        a.drive.fault = { Fault.SIGNED_OUT }; a.put("fav/n:3"); a.go(MINUTE); assertEquals(CloudState.SIGN_IN, a.state); val k = a.drive.calls; a.pace.now(); a.go(DAY); assertEquals(k, a.drive.calls); a.drive.fault = { null }; assertEquals(CloudSync.On.ON, a.s.turnOn(null)); a.go(MINUTE); assertEquals(CloudState.ON, a.state); assertEquals(0, a.s.index.waiting())
        // Deleted in Google.
        a.h.folder.emptied(); a.go(20 * MINUTE); assertEquals(CloudState.GONE, a.state); a.put("fav/n:4"); a.pace.now(); a.go(DAY); assertTrue("never quietly filled again", a.h.folder.files.isEmpty())
        val b = Run(a.h, a.keep, start = false).apply { store.load(a.store.toJson()); s.begin(); pace.homeDrawn(); go(MINUTE) }; assertEquals("also after a restart", CloudState.GONE, b.state); assertTrue(a.h.folder.files.isEmpty()); assertEquals(CloudSync.On.ON, b.s.turnOn(People(), again = true)); b.go(MINUTE); assertEquals(CloudState.ON, b.state)
        assertTrue("only kinds and fixed words: ${a.logs}", a.logs.all { it.matches(Regex("[A-Za-z ]{3,40}")) })
    }

    @Test fun whatArrivesIsShown_andGoesToTheHub() {
        val a = Run(); a.person(); a.s.turnOn(null); a.pace.homeDrawn(); a.go(MINUTE); val b = Run(a.h, hub = "hubA"); b.s.turnOn(People()); b.pace.homeDrawn(); b.go(MINUTE)
        b.shown = 0; b.hubWoken = 0; a.put("fav/n:1"); a.go(MINUTE); b.go(16 * MINUTE); assertFalse(b.store.get("p/$SAM/fav/n:1")!!.deleted); assertTrue(b.shown > 0 && b.hubWoken > 0); assertTrue("not as if somebody pressed it", b.store.dirtyRecords().any { it.key.endsWith("n:1") && it.ts < a.h.t - MINUTE })
        a.shown = 0; a.put("watched/s:t1", "{\"codes\":[\"s01e01\"]}"); a.put("watched/s:t1", "{\"codes\":[\"s01e01\",\"s01e02\"]}"); assertTrue("\"marks\"" in a.store.get("p/$SAM/watched/s:t1")!!.value!!); assertEquals("marks beside a list are nothing to show", 0, a.shown)
        val w = a.h.folder.writes; val f = a.keep.writes; a.go(20 * MINUTE); assertTrue(a.h.folder.writes > w); val at = a.h.folder.writes; val flash = a.keep.writes; repeat(8) { a.go(HOUR); b.go(HOUR) }; assertEquals("at rest nothing is sent", at, a.h.folder.writes - 0); assertTrue("nor written to flash: ${a.keep.writes - flash}", a.keep.writes - flash <= 1 && f > 0)
    }

    /** The household's first big sync: a hub is given 200 at a time, and it doesn't take all evening. */
    @Test fun aLotForTheHubGoesQuickly() {
        val a = Run(); a.person(); repeat(900) { a.store.put("p/$SAM/movies/m:$it", "{}") }; a.tidy(); a.s.turnOn(null); a.pace.homeDrawn(); a.go(MINUTE)
        val b = Run(a.h, hub = "hubA"); b.s.turnOn(People()); b.pace.homeDrawn(); val from = a.h.t; var most = 0
        while (b.store.live("p/$SAM/movies/").size < 900 && a.h.t - from < HOUR) { b.go(30_000); most = maxOf(most, b.store.dirtyCount()); b.store.applySync("hubA", b.store.dirtyRecords(), emptyList(), 1); b.s.hub.synced(b.h.t, 0, emptyList(), listOf(Record("x", null, 1, "z")), false) }
        assertTrue("${(a.h.t - from) / MINUTE} min", a.h.t - from <= 5 * MINUTE); assertTrue("$most at once", most <= CloudMerge.HUB_ROOM + 1)
    }

    /** A TV that joins a hub isn't sure whose home that is; one whose own hub moved is. */
    @Test fun anotherHomePausesIt() {
        val a = Run(hub = "hubA"); a.person(); a.s.turnOn(null); a.pace.homeDrawn(); a.go(MINUTE); a.hub = "hubB"; a.s.hubMoved("hubB"); a.go(20 * MINUTE); assertEquals("our own hub, moved", CloudState.ON, a.state)
        a.hub = "stranger"; a.put("fav/n:1"); val c = a.drive.calls; a.go(HOUR); assertEquals(CloudState.OTHER_HOME, a.state); assertEquals("not a word", c, a.drive.calls); a.hub = null; a.go(HOUR); assertEquals("nor once it left again: their lists are here by now", c, a.drive.calls)
        val b = Run(a.h, a.keep, hub = null, start = false).apply { store.load(a.store.toJson()); s.begin(); pace.homeDrawn(); go(HOUR) }; assertEquals("nor after a restart", CloudState.OTHER_HOME, b.state); assertTrue(b.drive.asked.isEmpty())
        b.s.sameHousehold(); b.go(MINUTE); assertEquals(CloudState.ON, b.state); assertEquals(0, b.s.index.waiting())
        val w = a.h.folder.writes; a.hub = "stranger"; a.s.turnOff(send = false); assertEquals("not theirs: off without sending", w, a.h.folder.writes); assertEquals(CloudState.OFF, a.state)
    }

    /** The hub's id and what the engine is told about it can't change in one step: a check that falls in between pauses nothing. */
    @Test fun aCheckWhileTheHubChanges() {
        for (from in listOf("hubA", null)) { val a = Run(hub = from); a.person(); a.s.turnOn(null); a.pace.homeDrawn(); a.go(MINUTE); a.s.hubMoved("mine"); a.go(20 * MINUTE); assertEquals(CloudState.ON, a.state); a.hub = "mine"; a.go(20 * MINUTE); assertEquals(CloudState.ON, a.state); a.hub = "stranger"; a.go(20 * MINUTE); assertEquals(CloudState.OTHER_HOME, a.state) }
    }

    /** A small TV can run out of memory over a big file. The loop lives on, says it isn't up to date, and tries again. */
    @Test fun outOfMemoryIsATroubleLikeAnother() {
        val a = Run(); a.person(); a.s.turnOn(null); a.pace.homeDrawn(); a.go(MINUTE); for (what in listOf("list", "read", "update")) { a.drive.fault = { if (it == what) throw OutOfMemoryError() else null }
            val b = Run(a.h); b.s.turnOn(People()); b.pace.homeDrawn(); b.go(MINUTE); b.put("fav/n:$what"); b.go(MINUTE); a.put("fav/n:mine$what"); a.go(40 * MINUTE); assertEquals(what, CloudState.WAITING, a.state); a.drive.fault = { null }; a.go(20 * MINUTE); assertEquals(what, CloudState.ON, a.state); assertTrue(a.store.get("p/$SAM/fav/n:$what") != null) }
        // The loop itself, running.
        var n = 0; val c = Run(House(withHub = false), start = false); c.person(); c.s.turnOn(null); c.drive.fault = { n++; throw OutOfMemoryError() }; c.pace.homeDrawn(); c.h.t += 6_000; c.s.start(); fun until(f: () -> Boolean) { val end = System.currentTimeMillis() + 5_000; while (!f()) { assertTrue(System.currentTimeMillis() < end); Thread.sleep(5) } }
        c.pace.now(); until { n == 1 }; Thread.sleep(50); c.drive.fault = { null }; c.pace.now(); until { c.state == CloudState.ON && c.s.status.value.lastOk > 0 }; c.s.close()
    }

    // ---------------------------------------------------------------- nothing waits for Google: real threads, real time

    /** Google that never answers until it's let go. */
    private class Hangs(private val to: FakeDrive) : CloudStore by to {
        @Volatile var gate: CountDownLatch? = null; @Volatile var inside = CountDownLatch(1); val done = ConcurrentLinkedQueue<String>()
        private fun <T> held(what: String, f: () -> T): T { gate?.let { inside.countDown(); it.await(20, TimeUnit.SECONDS) }; return f().also { done += what } }
        override fun list() = held("list") { to.list() }
        override fun read(id: String, maxBytes: Int) = held("read") { to.read(id, maxBytes) }
        override fun update(id: String, body: ByteArray) = held("update") { to.update(id, body) }
        override fun create(id: String, name: String, body: ByteArray) = held("create") { to.create(id, name, body) }
    }
    private class Live(val h: House, val hub: HomeHub) {
        private val from = System.nanoTime(); private val t0 = h.t; fun up() = (System.nanoTime() - from) / 1_000_000
        val clock = TrustedClock({ t0 + 90_000 + up() }, { up() }); val store = RecordStore("me00me00me00me00", { clock.now() }); val drive = Hangs(FakeDrive(h.folder)); val pace = CloudPace({ up() }, { 0.0 }); val dir = java.nio.file.Files.createTempDirectory("cloud").toFile()
        @Volatile var joined = false; var creds: DeviceCreds? = null
        val s = CloudSync(store, clock, pace, CloudSync.OnFlash(dir), "t", object : CloudSync.Host { override val hubId get() = if (joined) creds!!.hubId else null; override fun wakeSync() {}; override fun listsChanged() {}; override fun keepStore() {}; override fun log(what: String) {} }) { f -> FakeDrive(h.folder).onTime = {}; learn = f; drive }
        lateinit var learn: (Long, Long) -> Unit
        val wire = HubTransport { m, p, b, x -> hub.call(m, p, b, x) }
        fun client() = SyncClient(store, wire, creds, { clock.now() }).also { it.cloud = s.hub }
        init { store.onChanged = s::changed }
        fun pair() { creds = client().also { it.pair(hub.code(), "Office") }.creds; joined = true }
        fun person() = store.put("profile/$SAM", "{\"name\":\"Sam\",\"pin\":\"\",\"order\":1}")
        fun end() { s.close(); dir.deleteRecursively() }
    }
    /** Two syncs in one millisecond only happen in here; a hub that puts both at that moment keeps the first of two presses. */
    private fun ticking(f: () -> Long): () -> Long { val last = java.util.concurrent.atomic.AtomicLong(); return { last.updateAndGet { maxOf(it + 1, f()) } } }
    private fun took(f: () -> Unit): Long { val n = System.nanoTime(); f(); return (System.nanoTime() - n) / 1_000_000 }

    @Test fun googleHangs_andTheHubSyncAndAJoinDontNotice() {
        val h = House(withHub = false); val t0 = h.t; val from = System.nanoTime(); val hub = BuiltIn(ticking { t0 + (System.nanoTime() - from) / 1_000_000 }); val a = Live(h, hub); a.person(); a.store.put("p/$SAM/watched/s:1", "{\"codes\":[\"s01e01\"]}"); a.pair()
        a.client().sync(); a.learn(t0, 0); assertEquals(CloudSync.On.ON, a.s.turnOn(null)); a.client().sync()
        val gate = CountDownLatch(1); a.drive.inside = CountDownLatch(1); a.drive.gate = gate; a.pace.homeDrawn(); a.pace.now(); a.s.start(); a.pace.now(); assertTrue("a check is under way", a.drive.inside.await(3, TimeUnit.SECONDS))
        val syncs = (1..20).map { n -> took { a.store.put("p/$SAM/watched/s:1", Json.obj("codes" to (1..n).map { "s01e%02d".format(it) })); a.client().sync() } }; assertTrue("hub syncs while Google hangs: $syncs ms", syncs.max() < 500)
        assertEquals("nothing left", 0, a.store.dirtyCount()); val join = took { assertNull(a.client().join { emptyMap() }) }; assertTrue("a join: $join ms", join < 1_000); println("Google hanging: 20 hub syncs, slowest ${syncs.max()} ms; a join, $join ms")
        val off = took { a.s.turnOff() }; assertTrue("turning it off: $off ms", off in 14_000..17_000); gate.countDown(); a.end()
    }

    /** An answer left behind still lands before anything newer is sent: the last file in the copy is the newest. */
    @Test fun aCallLeftBehindNeverLandsOnTopOfANewerOne() {
        val got = ConcurrentLinkedQueue<String>(); val gate = CountDownLatch(1); val inside = CountDownLatch(1)
        val to = object : CloudStore by FakeDrive(FakeFolder({ 1 })) { override fun update(id: String, body: ByteArray): CloudStore.Item { if (String(body) == "old") { inside.countDown(); gate.await() }; got += String(body); return CloudStore.Item(id, "", null, 0, 0, 0) } }
        val l = CloudSync.Line(to); var e: Throwable? = null; val x = Thread { e = runCatching { l.update("a", "old".toByteArray()) }.exceptionOrNull() }.apply { start() }; inside.await(); l.cut(); x.join(2_000); assertTrue("$e", e is CloudError.Offline && l.takeCut() && !l.takeCut()); assertTrue(runCatching { l.list() }.isFailure); l.uncut()
        val y = Thread { l.update("a", "new".toByteArray()) }.apply { start() }; Thread.sleep(50); assertTrue(got.isEmpty()); gate.countDown(); y.join(2_000); assertEquals(listOf("old", "new"), got.toList())
    }

    /** The app as it runs, a few hundred times over: presses, the hub sync, the runner, saving, and a join that starts during a check. */
    @Test fun nothingWaitsForEverything() {
        val rounds = 300; var slowest = 0L
        for (i in 1..rounds) {
            val h = House(withHub = false, seed = i.toLong()); val t0 = h.t; val from = System.nanoTime(); val hub = BuiltIn(ticking { t0 + (System.nanoTime() - from) / 1_000_000 }); val a = Live(h, hub); a.person(); for (k in 0 until 40) a.store.put("p/$SAM/fav/$k", "{}")
            val other = RecordStore("other0000other00", { t0 }); other.put("profile/$SAM", "{\"name\":\"Sam\",\"pin\":\"\",\"order\":1}"); other.put("p/$SAM/watched/s:0", "{\"codes\":[\"s09e01\"]}"); SyncClient(other, a.wire, null, { t0 }).apply { pair(hub.code(), "Other") }.sync()
            a.learn(t0, 0); a.s.turnOn(null); a.pace.homeDrawn(); a.s.start(); if (i % 2 == 0) a.pair()
            val go = CountDownLatch(1); val failed = ConcurrentLinkedQueue<Throwable>(); val one = Any()
            fun thread(name: String, f: () -> Unit) = Thread({ go.await(); try { f() } catch (e: Throwable) { failed += e } }, name).apply { isDaemon = true; start() }
            val all = listOf(
                thread("presses") { for (k in 0 until 200) if (k % 3 == 0) synchronized(a.store) { val l = "p/$SAM/watched/s:${k % 5}"; a.store.put(l, Json.obj("codes" to ((a.store.value(l)?.get("codes") as? List<*>).orEmpty() + "s01e%02d".format(k)).distinct())) } else a.store.put("p/$SAM/fav/${k % 40}", "{\"n\":$k}") },
                thread("hub") { if (i % 2 == 0) repeat(12) { synchronized(one) { a.client().sync() } } else { Thread.sleep(i % 4L); a.pair(); a.client().join { emptyMap() }; repeat(6) { a.client().sync() } } },
                thread("runner") { repeat(30) { a.pace.now(); Thread.sleep(1) } },
                thread("later") { repeat(40) { a.s.run().settle(); a.s.run().save() } })
            val n = System.nanoTime(); go.countDown()
            for (t in all) { t.join((2_000 - (System.nanoTime() - n) / 1_000_000).coerceAtLeast(1)); assertFalse("round $i: ${t.name} stuck in ${t.stackTrace.take(8)}; locked together: ${java.lang.management.ManagementFactory.getThreadMXBean().findDeadlockedThreads()?.size ?: 0}", t.isAlive) }
            slowest = maxOf(slowest, (System.nanoTime() - n) / 1_000_000)
            assertTrue("round $i: ${failed.map { it.toString() + it.stackTrace.take(4) }}", failed.isEmpty())
            // Nobody's press was lost, or stamped by the wrong clock, on the way.
            a.s.run().settle(); a.client().sync(); a.client().sync(); a.s.run().settle(); assertFalse("round $i", a.clock.holding)
            for (k in 0 until 40) assertEquals("round $i", "{\"n\":${(0 until 200).last { it % 3 != 0 && it % 40 == k }}}", a.store.get("p/$SAM/fav/$k")!!.value)
            for (k in 0 until 200 step 3) assertTrue("round $i: episode $k", "s01e%02d".format(k) in a.store.get("p/$SAM/watched/s:${k % 5}")!!.value!!.substringBefore("marks"))
            for (r in a.store.live("p/$SAM/fav/")) assertTrue("round $i: ${r.ts - t0}", r.ts - t0 in -3_000..5_000)
            val hubs = a.client().peek().associateBy { it.key }; for (r in a.store.all()) assertEquals("round $i: the hub has it too", r, hubs[r.key]); assertTrue("round $i: the other TV's episode is still there", "s09e01" in a.store.get("p/$SAM/watched/s:0")!!.value!!.substringBefore("marks"))
            a.end()
        }
        println("$rounds rounds, no deadlock, slowest $slowest ms")
    }
}
