package me.proctor.shieldplayer.sync

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import me.proctor.shieldplayer.AccountCheck
import me.proctor.shieldplayer.Credentials
import me.proctor.shieldplayer.Xtream
import me.proctor.shieldplayer.sync.SyncManager.Access
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.net.InetAddress

/** A TV on an in-memory hub with two made-up logins, a hub that can go away, and a TV service that says how many are watching. */
private class House {
    val ctx: Context = org.robolectric.RuntimeEnvironment.getApplication()
    val sync = SyncManager.get(ctx)
    private val url = "http://192.168.1.80:8765"
    // Nothing listens there: the check a lease makes fails at once, as with a provider that doesn't answer it.
    private val server = "http://127.0.0.1:9"
    val own = Credentials(server, "viewer1", "made-up-1")
    fun hub(seed: Byte, id: String = "hub$seed") = HubCore(id, "Cats Eye hub", ByteArray(32) { seed }).apply {
        writeSecrets(Json.obj("logins" to listOf(1, 2).map { mapOf("id" to "L$it", "label" to "Login $it", "server" to server, "username" to "viewer$it", "password" to "made-up-$it") }))
    }
    val real = hub(7)
    fun answers(h: HubCore) = HubTransport { m, p, b, hd -> h.handle(m, p, hd.mapKeys { it.key.lowercase() }, b, InetAddress.getByName("192.168.1.9")) }
    val gone = HubTransport { _, _, _, _ -> throw java.net.ConnectException("no route") }
    @Volatile var at: HubTransport = answers(real)
    val calls = java.util.Collections.synchronizedList(ArrayList<Pair<String, String>>())
    /** Who the service was asked about, and its answer. */
    val asked = java.util.Collections.synchronizedList(ArrayList<String>())
    @Volatile var service: AccountCheck? = watching(0)
    val lost = java.util.Collections.synchronizedList(ArrayList<String>())

    init {
        sync.transportFor = { u -> if (u == url) HubTransport { m, p, b, h -> calls += p to b; at.call(m, p, b, h) } else gone }
        sync.accountCheckFor = { c -> asked += c.username; service }
        sync.awayTimes = AwayRules.Times(oursMs = 400, turnGapMs = 200, turnMs = 150, lookLeasedMs = 100L..200L, settleStepMs = 50, lookAfterMs = 300L..400L, lookAgainMs = 100L..200L, hubRetryMs = 500, tickMs = 50, noStandsMs = 0)
        CoroutineScope(Dispatchers.Unconfined).launch { sync.leaseLost.collect { lost += it } }
        sync.pair(url, real.currentCode(), "Office")
        // The login saved on this TV came from the hub.
        val first = play() as Access.Ok
        assertEquals("viewer1", first.creds.username)
        sync.release(first.leaseId); Thread.sleep(300)
        calls.clear(); asked.clear()
    }
    fun play(purpose: String = "live") = runBlocking { sync.acquire(own, purpose) }
    fun calls(path: String) = synchronized(calls) { calls.filter { it.first == path }.map { it.second } }
    fun until(what: String, ms: Long = 10_000, done: () -> Boolean) {
        val end = System.currentTimeMillis() + ms
        while (!done() && System.currentTimeMillis() < end) Thread.sleep(20)
        assertTrue(what, done())
    }
    fun syncs() { until("sync idle") { !sync.syncRunning }; sync.syncNow() }
}
private fun watching(n: Int, of: Int = 1) = AccountCheck(true, true, of, n)

/** 1.50: a hub login plays when the hub can't be reached and the TV service says it's free, and only then. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class PlayAwayTest {
    @Test fun aTvPlaysItsOwnLoginWithoutTheHubWhenItsFree() {
        val h = House()
        // At home nothing changes: one lease, no question to the service by this path, no note.
        val home = h.play() as Access.Ok
        assertEquals(1, h.calls("/v1/lease").size); assertNull(home.note); assertEquals(emptyList<String>(), h.asked)
        h.sync.release(home.leaseId); Thread.sleep(200)

        // The hub is gone, somebody else is watching on this login: it doesn't play, and says why.
        h.at = h.gone; h.service = watching(1); h.sync.awayTimes = h.sync.awayTimes.copy(graceMs = 0)
        assertEquals(AwayWords.IN_USE, h.play())
        assertEquals("only ever this TV's own login", setOf("viewer1"), h.asked.toSet())
        // The service can't be asked, or gives no count: no guess. "Play anyway" is the person's.
        h.service = null
        assertEquals(AwayWords.NO_ANSWER, h.play())
        h.service = watching(0).copy(counted = false)
        assertEquals(AwayWords.NO_COUNT, h.play())
        h.sync.playAnyway()
        val sure = h.play()
        assertTrue("$sure", sure is Access.Ok); h.sync.release((sure as Access.Ok).leaseId)

        // Free: it plays, on that login, with a handle the player can lose. The hub note was said once already.
        h.service = watching(0)
        val a = h.play() as Access.Ok
        assertEquals(h.own, a.creds); assertNotNull(a.leaseId); assertEquals(AwayWords.NOTE, sure.note); assertNull(a.note)
        // Side by side needs the hub: said, with no search for it.
        val t0 = System.currentTimeMillis()
        assertEquals(Multiview.Result.Refused(Multiview.Refusal.HUB_DOWN), runBlocking { h.sync.acquireMultiview(h.own, a.leaseId, { true }) })
        assertTrue(System.currentTimeMillis() - t0 < 1_000)
        h.sync.release(a.leaseId)

        // The next channel right after: the service may still count that stream, so it isn't asked, and the hub isn't searched for.
        h.sync.awayTimes = h.sync.awayTimes.copy(graceMs = 15_000)
        h.asked.clear(); h.service = watching(1)
        val t1 = System.currentTimeMillis()
        val next = h.play("vod")
        assertTrue("$next", next is Access.Ok); assertEquals(emptyList<String>(), h.asked)
        assertTrue("at once: ${System.currentTimeMillis() - t1} ms", System.currentTimeMillis() - t1 < 1_000)
        // While it plays, the same login isn't free for a second stream of this TV's either.
        assertEquals(AwayWords.IN_USE, h.play("guide-preview"))
        h.sync.release((next as Access.Ok).leaseId)
    }
}

/** The hub comes back under a stream that started without it: it gets a lease, and the picture isn't touched. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class HubBackMidStreamTest {
    @Test fun aStreamThatStartedWithoutTheHubGetsItsLease() {
        val h = House()
        h.at = h.gone
        val a = h.play() as Access.Ok
        h.calls.clear()
        // The id of its login isn't known (a TV updated from 1.49 while the hub was away): it's found, and nothing stays borrowed.
        h.ctx.getSharedPreferences("sync", Context.MODE_PRIVATE).edit().remove("hub_login_ids").commit()
        h.at = h.answers(h.real)
        h.syncs()
        h.until("a lease on the login that's playing") { h.calls("/v1/lease").any { "\"L1\"" in it && "\"live\"" in it } }
        Thread.sleep(500)
        assertEquals("the picture was never stopped", emptyList<String>(), h.lost)
        assertEquals("one lease, not one a second", 1, h.calls("/v1/lease").count { "\"live\"" in it })
        // The hub knows: another stream gets the other login, and this one is given back when it ends.
        val b = h.play() as Access.Ok
        assertEquals("viewer2", b.creds.username)
        h.sync.release(b.leaseId); h.sync.release(a.leaseId)
        Thread.sleep(500)
        val again = h.play() as Access.Ok
        assertEquals("the login came back", "viewer1", again.creds.username)
        h.sync.release(again.leaseId)
    }
}

/** Two TVs that both found the login free in the same second: the count shows it, and one stops. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class TwoTvsAtOnceTest {
    @Test fun oneOfThemStops() {
        val h = House()
        h.at = h.gone
        val a = h.play() as Access.Ok
        h.service = watching(2) // this TV, and another
        h.until("this TV let go") { h.lost.isNotEmpty() }
        assertEquals(listOf(a.leaseId), h.lost.toList())
        // Asking again (the player does) says what's going on instead of taking it back.
        h.service = watching(1)
        assertEquals(AwayWords.IN_USE, h.play())
        // Only a moment's double (a channel change): it plays on.
        h.lost.clear(); h.service = watching(0)
        val b = h.play() as Access.Ok
        h.asked.clear(); h.service = watching(2)
        h.until("looked once") { h.asked.size == 1 }
        h.service = watching(1)
        Thread.sleep(1_500)
        assertEquals(emptyList<String>(), h.lost)
        assertEquals("and then it's left alone", 2, h.asked.size)
        h.sync.release(b.leaseId)
    }
}

/** A no is a no: a TV the hub removed doesn't play because the hub then went away. Something else at its address isn't a no. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class RemovedTvTest {
    @Test fun aRemovedTvDoesNotPlayWithoutTheHub() {
        val h = House()
        h.at = h.answers(h.hub(9, "hub7")) // the hub, without this TV
        assertEquals(AwayWords.NOT_PAIRED, h.play())
        h.at = h.gone
        assertEquals(AwayWords.NOT_PAIRED, h.play())
        assertTrue("remembered across a restart", h.ctx.getSharedPreferences("sync", Context.MODE_PRIVATE).getBoolean("hub_said_no", false))
        assertEquals("the service isn't even asked", emptyList<String>(), h.asked)
        // Paired again: as before.
        h.at = h.answers(h.real); h.syncs()
        h.at = h.gone
        assertTrue(h.play() is Access.Ok)
    }

    @Test fun anotherDevicesLoginPageIsNotTheHubSayingNo() {
        val c = SyncClient(RecordStore("tv"), { _, _, _, _ -> HubResponse(401, "<html>Sign in to the hotel</html>") }, DeviceCreds("d", "00".repeat(32), "h"))
        assertTrue(runCatching { c.lease("live") }.exceptionOrNull() is HubUntrusted)
    }
}

/** The hub goes quiet under a stream it leased: the picture carries on, and stops only once the hub says no. (Takes two lease lengths.) */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class HubGoneMidStreamTest {
    @Test fun aPlayingStreamOutlivesTheHubAndRejoins() {
        val h = House()
        val a = h.play() as Access.Ok
        h.service = watching(1) // its own
        h.at = h.gone
        val end = System.currentTimeMillis() + 60_000
        while (h.asked.isEmpty() && System.currentTimeMillis() < end) Thread.sleep(100)
        assertEquals("not stopped at the lease's deadline", emptyList<String>(), h.lost)
        assertEquals("the service was asked about the login it's on", setOf("viewer1"), h.asked.toSet())
        // Back: it goes on under a lease.
        h.calls.clear(); h.at = h.answers(h.real); h.syncs()
        h.until("leased or renewed") { h.calls("/v1/lease/heartbeat").isNotEmpty() }
        Thread.sleep(500)
        assertEquals(emptyList<String>(), h.lost)
        // This TV is taken off the hub: at the deadline it stops, as before.
        h.at = h.answers(h.hub(9, "hub7"))
        h.until("a removed TV stops", 60_000) { h.lost.isNotEmpty() }
        assertEquals(listOf(a.leaseId), h.lost.toList())
        assertEquals(AwayWords.NOT_PAIRED, h.play())
    }
}

/** What the service's answer means. */
class AwayRulesTest {
    @Test fun theCountDecides() {
        assertEquals(AwayRules.Says.FREE, AwayRules.read(watching(0)))
        assertEquals(AwayRules.Says.IN_USE, AwayRules.read(watching(1)))
        assertEquals(AwayRules.Says.FREE, AwayRules.read(watching(1, of = 2)))
        assertEquals(AwayRules.Says.NO_ANSWER, AwayRules.read(null))
        assertEquals(AwayRules.Says.BAD_LOGIN, AwayRules.read(AccountCheck(false, true, 1, 0)))
        assertEquals(AwayRules.Says.INACTIVE, AwayRules.read(AccountCheck(true, false, 1, 0)))
        // While this TV plays it's in the count itself.
        assertFalse(AwayRules.crowded(watching(1))); assertTrue(AwayRules.crowded(watching(2))); assertFalse(AwayRules.crowded(null))
    }

    @Test fun aReplyWithNoCountSaysSo() {
        assertTrue(Xtream.checkAuth("""{"user_info":{"auth":1,"active_cons":"0","max_connections":"1"}}""").counted)
        assertFalse(Xtream.checkAuth("""{"user_info":{"auth":1,"max_connections":"1"}}""").counted)
        assertFalse(Xtream.checkAuth("""{"user_info":{"auth":1,"active_cons":"","max_connections":"1"}}""").counted)
        assertEquals(AwayRules.Says.NO_COUNT, AwayRules.read(watching(0).copy(counted = false)))
    }
}

/** The hub's address on another network is another household's hub: it says "not paired" too, and that isn't our hub's word. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AnotherHouseholdsHubTest {
    @Test fun itsNoIsNotRemembered() {
        val h = House()
        h.at = h.answers(h.hub(9))
        val a = h.play()
        assertTrue("$a", a is Access.Ok); h.sync.release((a as Access.Ok).leaseId)
        assertFalse(h.ctx.getSharedPreferences("sync", Context.MODE_PRIVATE).getBoolean("hub_said_no", false))
        // It counts as our hub not being there, so the next play doesn't look for it again.
        h.syncs(); h.syncs()
        assertTrue(h.sync.hubDown.value)
    }
}

/** This TV's own ended streams still counted by the service: it never takes them for somebody else. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class OwnStreamsStillCountedTest {
    @Test fun aLoneTvPlaysOn() {
        val h = House()
        h.at = h.gone; h.sync.awayTimes = h.sync.awayTimes.copy(oursMs = 3_000)
        val preview = h.play("guide-preview") as Access.Ok
        h.sync.release(preview.leaseId)
        val a = h.play() as Access.Ok
        val slot = me.proctor.shieldplayer.StreamSlot("live"); h.sync.bindSlot(a.leaseId, slot)
        val ended = System.currentTimeMillis()
        h.service = watching(2) // the preview, and this one
        Thread.sleep(2_000)
        slot.enter(this); slot.exit(this) // a channel change: that one is counted for a while now
        while (System.currentTimeMillis() < ended + 4_500) Thread.sleep(20)
        h.service = watching(1)
        Thread.sleep(2_000)
        assertEquals("never stopped itself", emptyList<String>(), h.lost)
        assertTrue("and it did look, once it could tell", h.asked.isNotEmpty())
        h.sync.release(a.leaseId)
    }

    /** Playing again after more than a moment: it waits for its own last stream to go, and says that it's checking. */
    @Test fun itWaitsForItsOwnLastStream() {
        val h = House()
        h.at = h.gone; h.sync.awayTimes = h.sync.awayTimes.copy(oursMs = 14_000, graceMs = 0)
        val a = h.play() as Access.Ok
        h.service = watching(1); h.sync.release(a.leaseId); val ended = System.currentTimeMillis()
        var said = false
        CoroutineScope(Dispatchers.Unconfined).launch { h.sync.awayChecking.collect { if (it) { said = true; Thread { Thread.sleep(maxOf(0, ended + 9_000 - System.currentTimeMillis())); h.service = watching(0) }.start() } } }
        val b = h.play()
        assertTrue("$b", b is Access.Ok); assertTrue("it said so", said); assertFalse(h.sync.awayChecking.value)
        h.sync.release((b as Access.Ok).leaseId)
    }
}

/** Four from the recheck. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class RemovedDuringTheOutageTest {
    @Test fun thePictureStopsWhenTheHubIsBackAndSaysNo() {
        val h = House()
        val a = h.play() as Access.Ok
        h.service = watching(1); h.at = h.gone
        h.until("carried on, and looked at", 70_000) { h.asked.isNotEmpty() }
        assertEquals(emptyList<String>(), h.lost)
        h.at = h.answers(h.hub(9, "hub7")); h.syncs() // our hub, and this TV was taken off it meanwhile
        h.until("it stops", 5_000) { h.lost.isNotEmpty() }
        assertEquals(listOf(a.leaseId), h.lost.toList())
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class CheckingYourLoginTest {
    /** The hub comes back while it waits for its own last stream: it's asked, not waited past. */
    @Test fun theHubComingBackEndsTheWait() {
        val h = House()
        h.at = h.gone; h.sync.awayTimes = h.sync.awayTimes.copy(oursMs = 40_000, graceMs = 0)
        val a = h.play() as Access.Ok
        h.service = watching(1); h.sync.release(a.leaseId); val ended = System.currentTimeMillis()
        CoroutineScope(Dispatchers.Unconfined).launch { h.sync.awayChecking.collect { if (it) Thread { h.at = h.answers(h.real); h.syncs() }.start() } }
        val b = h.play()
        assertTrue("$b", b is Access.Ok && !b.leaseId!!.startsWith("away-"))
        assertTrue("at once", System.currentTimeMillis() - ended < 25_000)
        h.sync.release((b as Access.Ok).leaseId)
    }

    /** "In use" that may be this TV's own last stream isn't kept for the next press. */
    @Test fun anInUseThatMayBeItsOwnIsNotKept() {
        val h = House()
        h.at = h.gone; h.sync.awayTimes = h.sync.awayTimes.copy(oursMs = 60_000, graceMs = 0, noStandsMs = 30_000)
        val a = h.play() as Access.Ok
        h.service = watching(1); h.sync.release(a.leaseId)
        assertEquals(AwayWords.IN_USE, h.play("guide-preview"))
        h.service = watching(0)
        val b = h.play()
        assertTrue("$b", b is Access.Ok); h.sync.release((b as Access.Ok).leaseId)
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class HeldForLongTest {
    /** Another TV keeps the login on the hub, and nobody is over the limit: asked less and less, whatever else the hub answers. */
    @Test fun itAsksLessAndLess() {
        val h = House()
        h.at = h.gone; h.sync.awayTimes = h.sync.awayTimes.copy(hubRetryMs = 300)
        assertTrue(h.play() is Access.Ok); h.service = watching(1)
        val other = SyncClient(RecordStore("other"), h.answers(h.real), null).apply { pair(h.real.currentCode(), "Living room") }
        assertTrue(other.lease("live", loginId = "L1") is SyncClient.LeaseResult.Got)
        h.at = h.answers(h.real); h.calls.clear(); h.asked.clear()
        val end = System.currentTimeMillis() + 9_000
        while (System.currentTimeMillis() < end) { h.syncs(); Thread.sleep(100) }
        val asks = h.calls("/v1/lease").size
        assertTrue("asked the hub $asks times, the service ${h.asked.size}", asks in 3..9 && h.asked.size in 3..9)
        h.service = watching(2)
        h.until("still noticed", 20_000) { h.lost.isNotEmpty() }
    }
}

/** The hub is back and another TV has this login: the count is looked at again, and nothing is borrowed to find that out. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class LoginGivenAwayTest {
    @Test fun aQuietLookIsNotTheLastWord() {
        val h = House()
        h.at = h.gone
        h.play().let { assertTrue(it is Access.Ok) }
        h.service = watching(1); h.asked.clear()
        h.until("a quiet look") { h.asked.isNotEmpty() }; Thread.sleep(500)
        val other = SyncClient(RecordStore("other"), h.answers(h.real), null).apply { pair(h.real.currentCode(), "Living room") }
        assertTrue(other.lease("live", loginId = "L1") is SyncClient.LeaseResult.Got)
        h.calls.clear(); h.at = h.answers(h.real); h.syncs()
        h.until("asked for twice") { h.calls("/v1/lease").size >= 2 }
        assertEquals("no login borrowed to find the id", 0, h.calls("/v1/lease").count { "\"test\"" in it })
        assertEquals("nobody else is playing: it stays on", emptyList<String>(), h.lost)
        h.service = watching(2)
        h.until("this TV stops") { h.lost.isNotEmpty() }
    }
}

/** A stream that ends while its lease is on the way back: the network has nothing to do with how fast the player closes. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ReleaseDoesNotWaitTest {
    @Test fun aSlowHubDoesNotHoldTheMainThread() {
        val h = House()
        h.at = h.gone
        val a = h.play() as Access.Ok
        val inRelease = java.util.concurrent.CountDownLatch(1); val real = h.answers(h.real)
        h.at = HubTransport { m, p, b, hd ->
            if (p == "/v1/lease/release") { inRelease.countDown(); Thread.sleep(4_000) }
            real.call(m, p, b, hd).also { if (p == "/v1/lease" && "\"live\"" in b) h.sync.release(a.leaseId) } // Back, at that moment
        }
        h.syncs()
        assertTrue(inRelease.await(10, java.util.concurrent.TimeUnit.SECONDS))
        val t0 = System.currentTimeMillis()
        h.sync.release("some other stream")
        assertTrue("${System.currentTimeMillis() - t0} ms", System.currentTimeMillis() - t0 < 1_000)
    }
}

/** A long list goes in slices. One that fails after an earlier one brought changes: the screens still hear of those. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class CutOffSyncShowsWhatCameTest {
    @Test fun theListsAreReadAgain() {
        val h = House(); h.syncs()
        val theirs = RecordStore("other"); val other = SyncClient(theirs, h.answers(h.real), null).apply { pair(h.real.currentCode(), "Living room") }
        theirs.put("p/x/movies/new", "{\"title\":\"From the other TV\"}"); other.sync()
        val real = h.answers(h.real); var n = 0
        h.at = HubTransport { m, p, b, hd -> if (p == "/v1/sync" && ++n > 1) throw java.io.IOException("cut"); real.call(m, p, b, hd) }
        repeat(1_200) { h.sync.store.put("p/x/movies/m$it", "{\"title\":\"${"x".repeat(200)}\"}") }
        val was = h.sync.dataVersion.value
        h.syncs()
        assertNotNull("it came", h.sync.store.get("p/x/movies/new"))
        assertTrue("and the app hears", h.sync.dataVersion.value > was)
    }
}

/** [Looks] against a service that counts an ended stream for 90 more seconds. Time is the test's own. */
class LooksTest {
    private val t = AwayRules.Times()
    private fun turn(id: String) = id.hashCode().mod(AwayRules.TURNS)

    /** TVs on one login. Each zaps at random for [zapFor] ms. Returns who stopped, and when. */
    private fun play(ids: List<String>, seed: Int, zapFor: Long, lag: Long = 90_000, forMs: Long = 45 * 60_000L): Map<String, Long> {
        val rnd = kotlin.random.Random(seed); val t0 = 1_800_000_000_000 + rnd.nextLong(3_600_000)
        class Tv(val id: String) { var closed = t0 - 5_000L; val started = t0 + rnd.nextLong(3_000); val looks = Looks(t, id, false, started, rnd); var on = true; var zap = started + rnd.nextLong(5_000, 120_000) }
        val tvs = ids.map { Tv(it) }; val stale = ids.map { t0 - 5_000L }.toMutableList() // each had the guide's preview on just before
        val stopped = LinkedHashMap<String, Long>()
        for (now in t0..t0 + forMs step 1_000) for (tv in tvs.filter { it.on && now >= it.started }) {
            if (now >= tv.zap && now - t0 < zapFor) { tv.closed = now; stale += now; tv.zap = now + rnd.nextLong(3_000, 200_000) }
            if (tv.looks.due(now, tv.closed)) {
                val n = tvs.count { it.on && now >= it.started } + stale.count { now - it < lag }
                if (tv.looks.answer(now, tv.closed, watching(n))) { tv.on = false; stale += now; stopped[tv.id] = now - t0 }
            }
        }
        return stopped
    }

    @Test fun aLoneTvNeverStopsItself() {
        val stopped = (1..500).count { play(listOf("tv$it"), it, zapFor = 40 * 60_000L).isNotEmpty() }
        assertEquals("of 500", 0, stopped)
    }

    @Test fun ofTwoExactlyOneStops() {
        var pairs = 0
        for (seed in 1..500) for (lag in listOf(200L, 90_000L)) {
            val ids = listOf("a$seed", "b${seed * 7}"); if (turn(ids[0]) == turn(ids[1])) continue
            pairs++
            assertEquals("seed $seed, lag $lag", 1, play(ids, seed, zapFor = 5 * 60_000L, lag = lag).size)
        }
        assertTrue(pairs > 700)
    }

    @Test fun aStreamThatLostItsLease() {
        val t0 = 1_800_000_000_000
        val l = Looks(t, "tv", true, t0)
        assertFalse("not before the hub has given the login out", (0L..14_000L step 1_000).any { l.due(t0 + it, 0) })
        assertTrue(l.due(t0 + 25_000, 0))
        // No answer isn't an answer: asked again, later and later.
        var now = t0 + 25_000L; val gaps = ArrayList<Long>()
        repeat(8) { assertFalse(l.answer(now, 0, null)); assertFalse(l.done); val from = now; while (!l.due(now, 0)) now += 1_000; gaps += now - from }
        assertTrue("$gaps", gaps.first() <= 41_000 && gaps.last() in 590_000..601_000)
        assertFalse(l.answer(now, 0, watching(1))); assertTrue(l.done); assertFalse(l.due(now + 1_000_000, 0))
        // The hub: another TV has it. Looked at again, and with nobody to take turns with, the third look is enough.
        l.heldByAnother(now); var n = 0; val from = now
        while (true) { if (l.due(now, 0)) { n++; if (l.answer(now, 0, watching(2))) break }; now += 1_000 }
        assertEquals(3, n); assertTrue(now - from < 90_000)
    }
}

/** "Play anyway" ends. */
class AnywayYesTest {
    private val hour = 3_600_000L
    @Test fun itEndsByItself() {
        val y = AnywayYes(); assertFalse(y.stands(0, false))
        y.say(hour); assertTrue(y.stands(2 * hour, false)); y.streamed(4 * hour)
        assertTrue("four hours from the last stream", y.stands(8 * hour - 1, false)); assertFalse(y.stands(8 * hour, false)); assertFalse(y.stands(5 * hour, false))
        y.say(hour); assertTrue("a long night on one channel", y.stands(9 * hour, true)); y.streamed(9 * hour); assertTrue(y.stands(10 * hour, false))
        y.touched(9 * hour + 60_000, 8 * hour, false); assertTrue("the film just ended", y.stands(9 * hour + 60_000, false))
        y.touched(11 * hour, 90 * 60_000, false); assertFalse("it slept", y.stands(11 * hour, false))
        y.say(hour); y.end(); assertFalse(y.stands(hour, false))
    }
}
