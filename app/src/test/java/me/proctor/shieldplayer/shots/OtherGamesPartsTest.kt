package me.proctor.shieldplayer.shots

import me.proctor.shieldplayer.game.GameData
import me.proctor.shieldplayer.game.NflChannels
import me.proctor.shieldplayer.AppState
import me.proctor.shieldplayer.game.ExtraScores
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 1.49: NFL Network in the ring comes from the lineup as the viewer sees it, only while an NFL game is on. Demo channels, made-up games. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w960dp-h540dp-land-xhdpi")
class OtherGamesPartsTest {
    @After fun done() { GameData.reset(); ExtraScores.reset() }

    @Test fun nflNetworkOnlyWithAGameOnAndNeverWhenHidden() {
        val asked = ArrayList<String>(); var state = "in"; var now = System.currentTimeMillis()
        val h = ShotHarness(); val s = h.state // (starting the app sets GameData up afresh)
        GameData.clock = { now }; ExtraScores.fetch = { u, _ -> asked += u; null }
        GameData.fetch = { u, _ -> if ("football/nfl" !in u) null else """{"events":[{"id":"1","date":"2026-12-27T18:00Z","status":{"type":{"state":"$state","shortDetail":"5:00 - 2nd"},"displayClock":"5:00","period":2},"competitions":[{"competitors":[{"homeAway":"home","score":"3","team":{"id":"1","abbreviation":"HHH","displayName":"Home Hawks"}},{"homeAway":"away","score":"0","team":{"id":"2","abbreviation":"AAA","displayName":"Away Ants"}}]}]}]}""" }
        fun network() = s.ringParts(null, { 30_000L }, AppState.RingFor.OPEN).others.filter { it.nfl == NflChannels.Kind.NETWORK }.map { it.channel.streamId }
        assertEquals("not in this lineup", emptyList<String>(), network())
        val c = s.surfLineup()[3]
        s.saveChannelEdits(s.channelEdits().withName(c.streamId, "NFL NETWORK HD")); h.settle(2_000) { s.surfLineup().any { it.name == "NFL NETWORK HD" } }
        assertEquals(listOf(c.streamId), network())
        state = "post"; now += 120_000; assertEquals("over at ESPN, still on here", listOf(c.streamId), network()); now += 31_000; assertEquals("no game on", emptyList<String>(), network())
        state = "in"; now += 120_000; assertEquals(listOf(c.streamId), network())
        s.hideChannel(s.surfLineup().first { it.streamId == c.streamId }); h.settle(3_000) { !s.isChannelVisible(c.streamId) }
        assertTrue(!s.isChannelVisible(c.streamId)); assertEquals("hidden stays hidden", emptyList<String>(), network())
        assertEquals("working out the ring reads no extra board", emptyList<String>(), asked)
    }

    @Test fun redZoneGoesByItsGuide() {
        var now = java.time.Instant.parse("2026-12-27T19:30:00Z").toEpochMilli(); var live = 2 // a Sunday afternoon, whatever day this runs
        val h = ShotHarness(); val s = h.state
        GameData.clock = { now }
        GameData.fetch = { u, _ -> if ("football/nfl" !in u) null else (1..live).joinToString(",", """{"events":[""", "]}") { """{"id":"$it","date":"2026-12-27T18:00Z","status":{"type":{"state":"in","shortDetail":"5:00 - 2nd"},"displayClock":"5:00","period":2},"competitions":[{"competitors":[{"homeAway":"home","score":"3","team":{"id":"1$it","abbreviation":"H$it","displayName":"Home Hawks$it"}},{"homeAway":"away","score":"0","team":{"id":"2$it","abbreviation":"A$it","displayName":"Away Ants$it"}}]}]}""" } }
        fun redZone() = s.ringParts(null, { 30_000L }, AppState.RingFor.CLOSED).others.filter { it.nfl == NflChannels.Kind.REDZONE }.map { it.channel.streamId }
        fun title(c: me.proctor.shieldplayer.Channel) = (System.currentTimeMillis() / 1000).let { t -> s.guide.programs(c, t - 1, t + 1).firstOrNull { it.isOn(t) }?.title }
        h.settle(5_000) { s.guide.data != null }
        val l = s.surfLineup(); val bare = l.first { title(it) == null }; val other = l.firstOrNull { c -> title(c)?.let { "nfl" !in it.lowercase() } == true }
        fun name(id: String, n: String?) { s.saveChannelEdits(s.channelEdits().withName(id, n)); h.settle(1_500) }
        name(bare.streamId, "NFL RED ZONE"); assertEquals("no guide, two games on", listOf(bare.streamId), redZone())
        live = 1; now += 120_000; assertEquals("no guide, one game on", emptyList<String>(), redZone())
        live = 2; now += 120_000; assertEquals(listOf(bare.streamId), redZone())
        now += 28 * 3600_000L; assertEquals("two games on Monday evening, and no RedZone", emptyList<String>(), redZone())
        fun tuned(c: me.proctor.shieldplayer.Channel) = s.ringParts(c, { 30_000L }, AppState.RingFor.CLOSED).others.filter { it.nfl == NflChannels.Kind.REDZONE }
        val rz = s.surfLineup().first { it.streamId == bare.streamId }
        assertEquals("on it past 8:30: its card stays, and Up and Down with it", listOf(bare.streamId to true), tuned(rz).map { it.channel.streamId to it.steps })
        assertEquals("on another channel it isn't offered", emptyList<Any>(), tuned(s.surfLineup().first { it.streamId != bare.streamId }))
        now += 140 * 3600_000L; assertEquals("the next Sunday", listOf(bare.streamId), redZone())
        println("clock guide says: " + other?.let { title(it) })
        if (other != null) { name(other.streamId, "NFL REDZONE HD"); assertEquals("the guide lists something else", emptyList<String>(), redZone()) }
    }
}
