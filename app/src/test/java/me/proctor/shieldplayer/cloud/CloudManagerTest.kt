package me.proctor.shieldplayer.cloud

import android.content.Context
import me.proctor.shieldplayer.sync.HubTransport
import me.proctor.shieldplayer.sync.Json
import me.proctor.shieldplayer.sync.RecordStore
import me.proctor.shieldplayer.sync.SyncClient
import me.proctor.shieldplayer.sync.SyncManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/** 1.51: SyncManager itself with Drive on, used, off, and over a restart; the hub in memory, the folder made up, the time real. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class CloudManagerTest {
    private val ctx: Context = org.robolectric.RuntimeEnvironment.getApplication()
    private val sp get() = ctx.getSharedPreferences("sync", Context.MODE_PRIVATE)
    private val hub = BuiltIn({ System.currentTimeMillis() }); private val folder = FakeFolder({ System.currentTimeMillis() }); private val drives = ArrayList<FakeDrive>()
    private val bodies = java.util.Collections.synchronizedList(ArrayList<String>())
    private fun open(): SyncManager {
        SyncManager.Companion::class.java.enclosingClass.getDeclaredField("instance").apply { isAccessible = true }.set(null, null)
        return SyncManager.get(ctx).also { it.transportFor = { HubTransport { m, p, b, h -> if (p == "/v1/sync") bodies += b; hub.call(m, p, b, h) } }; it.cloudStoreFor = { f -> FakeDrive(folder).also { d -> d.onTime = { t -> f(t, 0) }; synchronized(drives) { drives += d } } } }
    }
    private fun until(what: String, ms: Long = 20_000, f: () -> Boolean) { val end = System.currentTimeMillis() + ms; while (!f()) { assertTrue("never: $what", System.currentTimeMillis() < end); Thread.sleep(50) } }

    /** Not on the main thread, which these tests run on. */
    private fun <T> off(f: () -> T): T { val r = java.util.concurrent.FutureTask(f); Thread(r).start(); return try { r.get(40, java.util.concurrent.TimeUnit.SECONDS) } catch (e: java.util.concurrent.ExecutionException) { throw e.cause!! } }

    /** Robolectric's own clock stands still by itself. */
    @org.junit.Before fun time() { Thread { var at = System.nanoTime(); while (true) { Thread.sleep(20); val n = System.nanoTime(); org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofNanos(n - at)); at = n } }.apply { isDaemon = true }.start() }

    @Test fun onUsedRestartedAndOff() {
        val a = open(); a.start(); assertNull("off, as every TV is", a.cloud); assertNull(a.store.onChanged); assertFalse(File(ctx.filesDir, "cloud").exists())
        assertTrue(a.pair("http://192.168.1.80:8765", hub.code()) is SyncManager.PairResult.Done)
        a.store.put("profile/$SAM", "{\"name\":\"Sam\",\"pin\":\"HASH\",\"order\":1}"); a.store.put("p/$SAM/watched/s:t1", "{\"codes\":[\"s01e01\"]}")
        assertEquals(CloudSync.On.ON, off { a.cloudOn() }); assertNotNull(a.cloud); until("sent") { a.cloudPace.homeDrawn(); folder.files.size >= 2 }
        until("up to date") { a.cloud!!.status.value.state == CloudState.ON }
        // Another TV, far away, on Google alone: what it adds comes here, to the screen and to the hub.
        val h = House(withHub = false); h.t = System.currentTimeMillis(); val far = RecordStore("far"); val index = CloudIndex(); val book = CloudBook(); val clock = TrustedClock(System::currentTimeMillis, { System.nanoTime() / 1_000_000 }); clock.learn(System.currentTimeMillis(), TrustedClock.From.GOOGLE)
        val run = CloudRun(FakeDrive(folder), StoreLists(far), index, book, clock, "t", "far", { false }, {}, {}); far.onChanged = { l, x -> l.forEach { run.changed(it, x) } }; run.connect(null); run.compare(); run.check()
        assertEquals("a PIN isn't in the copy", "set", Json.s(far.value("profile/$SAM"), "pin")); far.put("p/$SAM/fav/n:far", "{}"); run.check()
        val shown = a.dataVersion.value; a.cloudPace.now(); until("it came") { a.store.get("p/$SAM/fav/n:far") != null }; until("shown") { a.dataVersion.value > shown }; until("on the hub") { hub.core.allRecords().any { it.key == "p/$SAM/fav/n:far" } }
        until("kept") { File(ctx.filesDir, "cloud/state.json").isFile && File(ctx.filesDir, "cloud/index.log").isFile }; Thread.sleep(1_000)

        // The app is opened again: it goes on by itself, after Home is drawn and not before.
        a.cloud!!.close(); synchronized(drives) { drives.clear() }; val b = open(); b.start(); assertNotNull(b.cloud); b.store.put("p/$SAM/fav/n:early", "{}"); Thread.sleep(3_500); assertTrue("not a word to Google before Home is drawn", synchronized(drives) { drives.all { it.asked.isEmpty() } })
        until("the hub sync doesn't wait for that") { hub.core.allRecords().any { it.key.endsWith("n:early") } }; b.cloudPace.homeDrawn(); until("sent") { run.check(); far.get("p/$SAM/fav/n:early") != null }; assertEquals(CloudState.ON, b.cloud!!.status.value.state)

        // Off: nobody is told anything any more, the lists stay, and the hub hears what any TV would say.
        val had = b.store.live("p/").size; off { b.cloudOff() }; assertNull(b.cloud); assertNull(b.store.onChanged); assertEquals(had, b.store.live("p/").size); assertFalse(sp.contains("cloud_on")); until("quiet") { val n = bodies.size; Thread.sleep(2_500); bodies.size == n }
        bodies.clear(); val writes = folder.writes; b.store.put("p/$SAM/watched/s:t1", "{\"codes\":[\"s01e01\",\"s01e02\"]}"); until("synced") { b.store.dirtyCount() == 0 }; Thread.sleep(2_500)
        assertEquals("one request, for one change", 1, bodies.size); assertTrue(bodies[0], "{\\\"codes\\\":[\\\"s01e01\\\",\\\"s01e02\\\"]}\"" in bodies[0]); assertEquals(writes, folder.writes)
        val c = open(); c.start(); assertNull("and off it stays", c.cloud)
    }

    /** SyncManager.finishJoin with Drive on: the household's Sam has another id. Nothing goes to Google until somebody says it's one home; then nobody has lost anything. */
    @Test fun aJoinThroughTheApp() {
        val a = open(); a.start(); a.cloudPace.homeDrawn(); a.store.put("profile/$SAM", "{\"name\":\"Sam\",\"pin\":\"\",\"order\":1}"); a.store.put("p/$SAM/fav/n:1", "{}"); a.store.put("p/$SAM/watched/s:t1", "{\"codes\":[\"s01e01\"]}")
        assertEquals(CloudSync.On.ON, off { a.cloudOn() }); until("up to date") { a.cloud!!.status.value.state == CloudState.ON && folder.files.size >= 2 }
        val home = RecordStore("home"); home.put("profile/999999999999", "{\"name\":\"Sam\",\"pin\":\"HASH\",\"order\":1}"); home.put("p/999999999999/watched/s:t1", "{\"codes\":[\"s01e02\"]}"); hub.give(home.all(), null)
        // It asks before anything of the two homes is put together, and the answer is part of the join.
        val asked = a.pair("http://192.168.1.80:8765", hub.code()); assertEquals(SyncManager.PairResult.OtherHome(listOf("Sam")), asked); assertEquals(asked, a.homeAsk.value); assertTrue(a.joinPending); assertEquals("still its own", SAM, a.store.live("profile/").single().key.removePrefix("profile/"))
        val w = folder.writes; val had = hub.core.allRecords().size; a.cloudPace.now(); a.syncNow(); Thread.sleep(2_000); assertEquals("nothing goes to Google meanwhile", w, folder.writes); assertEquals("nor to the hub", had, hub.core.allRecords().size)
        assertTrue("asked again until it's answered", off { a.finishJoin(null, null) } is SyncManager.PairResult.OtherHome); assertTrue(off { a.finishJoin(null, null, sameHome = true) } is SyncManager.PairResult.Done); assertNull(a.homeAsk.value); assertFalse(a.joinPending)
        assertEquals("999999999999", a.store.live("profile/").single().key.removePrefix("profile/"))
        // The household's list is the later one, so it's what shows; what this TV had is remembered, and comes back when nobody has said otherwise for an hour (CloudJoinTest).
        assertEquals(listOf(true, true), listOf("s01e01", "s01e02").map { a.cloud!!.index.marks("p/$SAM/watched/s:t1")[it]?.on }); assertEquals("HASH", Json.s(a.store.value("profile/999999999999"), "pin"))
        until("goes on") { a.cloud!!.status.value.state == CloudState.ON && folder.writes > w }
        val far = RecordStore("far"); val clock = TrustedClock(System::currentTimeMillis, { System.nanoTime() / 1_000_000 }); clock.learn(System.currentTimeMillis(), TrustedClock.From.GOOGLE); val run = CloudRun(FakeDrive(folder), StoreLists(far), CloudIndex(), CloudBook(), clock, "t", "far", { false }, {}, {}); run.connect(null); run.check()
        assertEquals("one Sam, under the name the copy knew", listOf("profile/$SAM"), far.live("profile/").map { it.key }); assertFalse(far.get("p/$SAM/fav/n:1")!!.deleted); assertTrue("s01e02" in far.get("p/$SAM/watched/s:t1")!!.value!!); off { a.cloudOff() }
    }

    /** "No, turn Google Drive off here": it's off before the homes meet, and nothing of the new home ever reaches the old copy. */
    @Test fun aJoinToAnotherHousehold() {
        val a = open(); a.start(); a.cloudPace.homeDrawn(); a.store.put("profile/$SAM", "{\"name\":\"Sam\",\"pin\":\"\",\"order\":1}"); a.store.put("p/$SAM/fav/n:1", "{}"); assertEquals(CloudSync.On.ON, off { a.cloudOn() }); until("up to date") { a.cloud!!.status.value.state == CloudState.ON && folder.files.size >= 2 }
        val home = RecordStore("home"); home.put("profile/$RILEY", "{\"name\":\"Riley\",\"pin\":\"\",\"order\":1}"); home.put("p/$RILEY/fav/n:theirs", "{}"); hub.give(home.all(), null)
        assertTrue(a.pair("http://192.168.1.80:8765", hub.code()) is SyncManager.PairResult.OtherHome); val w = folder.writes; val r = off { a.finishJoin(null, null, sameHome = false) }; assertNull("off", a.cloud); assertNull(a.store.onChanged)
        assertTrue("$r", r is SyncManager.PairResult.Ask); assertTrue(off { a.finishJoin(null, mapOf(SAM to "new")) } is SyncManager.PairResult.Done); assertNotNull(a.store.get("p/$RILEY/fav/n:theirs")); Thread.sleep(1_500); assertEquals(w, folder.writes)
        assertTrue(folder.sent.none { (_, b) -> (CloudFiles.readTv(b) as? CloudFiles.Read.Ok)?.value?.records.orEmpty().any { RILEY in it.key } })
    }

    /** Deleted here: nothing left but the word for the others, and off here. Deleted on another TV: off as well, and Settings can say why. */
    @Test fun deletedOnOneTvIsOffOnTheOther() {
        val a = open(); a.start(); a.cloudPace.homeDrawn(); a.store.put("profile/$SAM", "{\"name\":\"Sam\",\"pin\":\"\",\"order\":1}"); assertEquals(CloudSync.On.ON, off { a.cloudOn() }); until("on") { a.cloud!!.status.value.state == CloudState.ON }; a.cloudEmail = "samandriley@example.com"; assertEquals("samandriley@example.com", a.cloudEmail)
        off { a.cloudDelete() }; assertNull(a.cloud); assertEquals(listOf("home.json"), folder.files.values.map { it.name }); assertNull(a.cloudEmail); assertTrue(a.cloudStartsOver); assertFalse("nobody did it elsewhere", a.cloudDeleted.value); assertNotNull(a.store.get("profile/$SAM"))
        assertEquals(CloudSync.On.GONE, off { a.cloudOn() }); assertNull(a.cloud); assertEquals(CloudSync.On.ON, off { a.cloudOn(again = true) }); assertFalse(a.cloudStartsOver); until("on again") { a.cloud!!.status.value.state == CloudState.ON }
        folder.files.values.single { it.name == "home.json" }.let { f -> val x = (CloudFiles.readHome(f.body) as CloudFiles.Read.Ok).value; f.body = CloudFiles.home(CloudFiles.Home(x.home, false, x.at, null)); f.modified++ }
        a.cloudPace.now(); until("off by itself") { a.cloud == null && a.cloudDeleted.value }; assertFalse(sp.contains("cloud_on")); assertEquals(SAM, a.store.live("profile/").single().key.removePrefix("profile/"))
    }

    /** A sign-in that worked and a first save that didn't: it's still off, and nothing listens. */
    @Test fun aFailedStartIsOff() {
        val a = open(); a.cloudStoreFor = { FakeDrive(folder).also { it.fault = { w -> if (w == "create") Fault.OFFLINE else null } } }; assertTrue(runCatching { off { a.cloudOn() } }.exceptionOrNull() is CloudError); assertNull(a.cloud); assertNull(a.store.onChanged); assertFalse(sp.contains("cloud_on"))
        a.cloudStoreFor = { null }; assertNull("a build without the app ID", off { a.cloudOn() }); assertNull(a.cloud)
    }

    /** Out of memory while it's turned on: still off, said in words, and nothing listens. */
    @Test fun outOfMemoryWhileTurningOnIsOff() {
        val a = open(); a.start(); for (at in listOf("about", "list", "create")) { a.cloudStoreFor = { f -> FakeDrive(folder).also { it.onTime = { t -> f(t, 0) }; it.fault = { w -> if (w == at) throw OutOfMemoryError() else null } } }
            val e = runCatching { off { a.cloudOn() } }.exceptionOrNull(); assertTrue("$at: $e", e is CloudError.NoMemory); assertNull(at, a.cloud); assertNull(a.store.onChanged); assertFalse(sp.contains("cloud_on")) }
        a.cloudStoreFor = { f -> FakeDrive(folder).also { it.onTime = { t -> f(t, 0) } } }; assertEquals("and then it works", CloudSync.On.ON, off { a.cloudOn() }); off { a.cloudOff() }
    }

    /** Two at once, and off while on is still asking Google: one after the other, one engine, and never the main thread. */
    @Test fun onAndOffTakeTurns() {
        val a = open(); a.start(); for (f in listOf({ a.cloudOn(); Unit }, { a.cloudOff() })) assertTrue("refused on the main thread", runCatching(f).exceptionOrNull() is IllegalStateException)
        var made = 0; a.cloudStoreFor = { f -> made++; FakeDrive(folder).also { d -> d.onTime = { t -> f(t, 0) }; d.fault = { Thread.sleep(20); null } } }
        val two = List(2) { java.util.concurrent.FutureTask { a.cloudOn() }.also { Thread(it).start() } }; assertEquals(listOf(CloudSync.On.ON, CloudSync.On.ON), two.map { it.get(20, java.util.concurrent.TimeUnit.SECONDS) }); assertTrue("$made", made <= 3); off { a.cloudOff() }; assertNull(a.cloud); assertNull(a.store.onChanged)
        val gate = java.util.concurrent.CountDownLatch(1); val inside = java.util.concurrent.CountDownLatch(1); a.cloudStoreFor = { FakeDrive(folder).also { it.fault = { inside.countDown(); gate.await(15, java.util.concurrent.TimeUnit.SECONDS); null } } }
        val on = java.util.concurrent.FutureTask { runCatching { a.cloudOn() } }; Thread(on).start(); assertTrue(inside.await(5, java.util.concurrent.TimeUnit.SECONDS)); val n = System.nanoTime(); off { a.cloudOff() }; val ms = (System.nanoTime() - n) / 1_000_000; gate.countDown()
        assertTrue("off doesn't wait for on: $ms ms", ms < 3_000); on.get(5, java.util.concurrent.TimeUnit.SECONDS); assertNull(a.cloud); assertNull(a.store.onChanged); assertFalse(sp.contains("cloud_on"))
    }

    /** This TV becomes the hub while Drive looks all the time: it's the same home, at every moment. */
    @Test fun becomingTheHubPausesNothing() {
        val a = open(); a.start(); assertTrue(a.pair("http://192.168.1.80:8765", hub.code()) is SyncManager.PairResult.Done); a.store.put("profile/$SAM", "{\"name\":\"Sam\",\"pin\":\"\",\"order\":1}"); assertEquals(CloudSync.On.ON, off { a.cloudOn() }); a.cloudPace.homeDrawn(); until("on") { a.cloud!!.status.value.state == CloudState.ON }
        val seen = java.util.Collections.synchronizedSet(HashSet<CloudState>()); val stop = java.util.concurrent.atomic.AtomicBoolean(); val w = Thread { while (!stop.get()) { a.cloudPace.now(); seen += a.cloud!!.status.value.state } }.apply { isDaemon = true; start() }
        off { a.becomeHub() }; Thread.sleep(1_500); stop.set(true); w.join(2_000); assertEquals(SyncManager.Mode.SELF, a.mode); assertFalse("$seen", CloudState.OTHER_HOME in seen); off { a.cloudOff() }
    }
}
