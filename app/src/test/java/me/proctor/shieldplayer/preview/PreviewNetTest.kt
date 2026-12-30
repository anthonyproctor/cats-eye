package me.proctor.shieldplayer.preview

import me.proctor.shieldplayer.Credentials
import me.proctor.shieldplayer.Screen
import me.proctor.shieldplayer.Tab
import me.proctor.shieldplayer.VodItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 1.37 A4 check 5 (JVM half): preview makes no network call. Every transport refuses at its gate, the process lock
 * refuses any socket that got past one, and a walk through Home, Live, Guide, a movie, a channel and the companion's
 * game touches no socket at all. The emulator half is tools/soak_tv.py --preview (a full capture, port 5353 included).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w960dp-h540dp-land-xhdpi")
class PreviewNetTest {
    private inline fun refuses(what: String, block: () -> Any?) {
        try { val r = block(); if (r != null && r != false && r !is Pair<*, *>) fail("$what answered $r in preview") } catch (e: PreviewOffline) { /* refused */ }
    }

    @Test fun everyTransportRefusesAndSocketsAreLocked() {
        Preview.enterForTest()
        val ctx = org.robolectric.RuntimeEnvironment.getApplication()
        val creds = Credentials("http://iptv.invalid:8080", "u", "p")
        refuses("xtream") { me.proctor.shieldplayer.XtreamClient(creds).login() }
        refuses("espn") { me.proctor.shieldplayer.game.EspnHttp.get("https://site.api.espn.com/apis/site/v2/sports/football/nfl/scoreboard", 1000) }
        refuses("where-to-watch") { me.proctor.shieldplayer.BoundedHttp.get("https://example.invalid/") }
        refuses("hub") { me.proctor.shieldplayer.sync.HttpTransport("http://192.168.1.20:8765").call("GET", "/v1/hello", "", emptyMap()) }
        refuses("hub server") { me.proctor.shieldplayer.sync.MiniHttp(1024) { _ -> me.proctor.shieldplayer.sync.MiniHttp.Resp.json(200, "{}") }.start(null, listOf(0)) }
        refuses("phone sign-in") { me.proctor.shieldplayer.PhoneSignInServer(me.proctor.shieldplayer.PhoneLink()) { _ -> java.util.concurrent.CompletableFuture.completedFuture(null) }.start() }
        refuses("extra guide") { me.proctor.shieldplayer.guide.Fetch.open("http://example.invalid/guide.xml", true) }
        refuses("updates") { me.proctor.shieldplayer.Updater(ctx).check().takeIf { it != me.proctor.shieldplayer.Updater.Answer.Failed } }
        refuses("top10") { me.proctor.shieldplayer.Top10Fetch.fetch("US", { false }) }
        refuses("cloud") { try { me.proctor.shieldplayer.cloud.GoogleHttp().signIn("code", "/device/code", emptyList()) } catch (e: me.proctor.shieldplayer.cloud.CloudError.Offline) { null } }
        me.proctor.shieldplayer.sync.SyncManager.get(ctx).discover() // returns without starting NSD
        for (k in listOf("xtream", "espn", "where-to-watch", "hub", "hub-server", "phone-sign-in", "extra-guide", "updates", "top10", "cloud", "nsd-discover"))
            assertTrue("$k refused at its gate (${NetGate.refusals})", (NetGate.refusals[k] ?: 0) > 0)
        // The process lock: a raw socket can't connect even if a caller skipped every gate.
        try { java.net.Socket().connect(java.net.InetSocketAddress(java.net.InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1)), 9), 500); fail("socket connected") } catch (e: java.io.IOException) { }
        try { java.net.ServerSocket(0); fail("server socket bound") } catch (e: java.io.IOException) { }
        assertTrue(NetGate.socketRefusals >= 2)
    }

    @Test fun walkingThePreviewTouchesNoSocket() {
        val h = PreviewHarness()
        val s = h.state
        assertTrue(s.isDemo)
        assertEquals(Preview.SERVER, s.creds!!.server)
        assertTrue("made-up catalog", s.library.live.sumOf { it.channels.size } >= 30)
        for (tab in listOf(Tab.HOME, Tab.LIVE, Tab.MOVIES, Tab.SHOWS, Tab.SPORTS)) { s.go(tab); h.settle(2_500) }
        s.screen = Screen.Guide(Screen.Browse(Tab.HOME)); h.settle(3_000)
        val movie = s.library.movies.first()
        s.screen = Screen.MovieDetail(movie, Screen.Browse(Tab.MOVIES)); h.settle(2_000)
        s.playVod(VodItem.Film(movie), 0); h.settle(4_000)
        val live = s.library.live.flatMap { it.channels }
        s.play("Live", "live:all", live, 0); h.settle(4_000)
        s.go(Tab.SPORTS); h.settle(6_000) { s.sportsUi.games.isNotEmpty() }
        assertTrue("the made-up game is there with no network", s.sportsUi.games.any { it.shortName == "DEN @ KC" })
        assertTrue("no made-up game is called a replay", s.sportsUi.reruns.isEmpty())
        assertEquals("no socket was even tried (gates: ${NetGate.refusals})", 0, NetGate.socketRefusals)
        // Callers may still ask (Where to watch, the Wikipedia originals list); each ask stops at its gate, before DNS.
        println("preview walk: gate refusals ${NetGate.refusals}, sockets ${NetGate.socketRefusals}")
        val known = setOf("nsd-discover", "where-to-watch", "images", "tmdb", "team-art", "imdb", "top10", "hub-feed")
        assertTrue("an unexpected transport was asked: ${NetGate.refusals.keys - known}", (NetGate.refusals.keys - known).isEmpty())
        assertNull(s.updateAvailable)
        // 1.34's Fantasy tile needs the hub's feed: none in preview, and the feed itself refuses at its gate.
        s.fantasyKick(); h.settle(1_000)
        assertNull("no Fantasy tile in preview", s.fantasy)
        assertEquals(me.proctor.shieldplayer.game.FantasyFeed.Outcome.REFUSED, s.sync.feedAnswer("fantasy").second)
        assertTrue((NetGate.refusals["hub-feed"] ?: 0) > 0)
    }
}
