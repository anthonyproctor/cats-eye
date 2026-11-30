package me.proctor.shieldplayer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 1.15 best feed: grouping heuristics, ranking and bounds. Every name here is a made-up fixture, no real lineup. */
class BestFeedTest {

    private var nextId = 1
    private fun ch(name: String, cat: String = "c1", epg: String? = null) = Channel((nextId++).toString(), name, cat, null, epgId = epg)
    private fun base(n: String) = FeedNames.parse(n).base

    // ---------------------------------------------------------------- names

    @Test fun qualityTagsComeOff() {
        listOf("Sportsnet One FHD", "Sportsnet One HD", "Sportsnet One 4K", "Sportsnet One RAW", "Sportsnet One UHD",
            "Sportsnet One HEVC", "Sportsnet One H265", "Sportsnet One 60FPS", "Sportsnet One SD", "Sportsnet One BACKUP",
            "Sportsnet One [FHD]", "Sportsnet One (Backup 2)", "Sportsnet One ᴴᴰ", "Sportsnet One | FHD", "SPORTSNET ONE - HD",
            "Sportsnet One ALT 2", "Sportsnet One Backup2", "Sportsnet One [FHD 2]").forEach {
            assertEquals(it, "SPORTSNET ONE", base(it))
        }
    }

    /** Review M2: "#1/#2", "(1)/(2)", "[01]/[02]" and "FEED 1/2" are distinct event channels and never merge. */
    @Test fun numberedEventsNeverMerge() {
        listOf(
            listOf("NHL #1", "NHL #2", "NHL #3"),
            listOf("ESPN+ (1)", "ESPN+ (2)"),
            listOf("NFL GAME #1", "NFL GAME #2", "NFL GAME #3"),
            listOf("NHL [01]", "NHL [02]"),
            listOf("NBA LEAGUE PASS FEED 1", "NBA LEAGUE PASS FEED 2"),
            listOf("MLB LINK 1", "MLB LINK 2"),
            listOf("PPV EVENT (#1)", "PPV EVENT (#2)"),
        ).forEach { names ->
            assertEquals(names.toString(), names.size, names.map { base(it) }.toSet().size)
            val chs = names.map { ch(it, "nhl") }
            assertTrue(names.toString(), FeedGrouping.groups(chs).all { it.size == 1 })
        }
        // The same numbered event in two qualities is still one channel.
        assertEquals(base("NHL #1 FHD"), base("NHL #1 HD"))
    }

    @Test fun numbersThatAreChannelsStay() {
        assertEquals("FAKESPORT 2", base("FakeSport 2 HD"))
        assertNotEquals(base("FakeSport HD"), base("FakeSport 2 HD"))
        assertNotEquals(base("Kanal 1 FHD"), base("Kanal 11 FHD"))
    }

    @Test fun namedBracketsStayPartOfTheName() {
        assertNotEquals(base("Moviebox (East) HD"), base("Moviebox (West) HD"))
        assertEquals(base("Moviebox (East) HD"), base("Moviebox (East) FHD"))
    }

    @Test fun countriesAreHeldApart() {
        val us = FeedNames.parse("US: Fakesports FHD"); val us2 = FeedNames.parse("Fakesports HD (US)")
        assertEquals("US", us.country); assertEquals("US", us2.country); assertEquals(us.base, us2.base)
        val uk = FeedNames.parse("Fakesports UK HD")
        assertEquals("UK", uk.country); assertEquals("FAKESPORTS", uk.base)
        // A one-word name is never read as a country suffix.
        assertNull(FeedNames.parse("US").country)
    }

    @Test fun displayNameKeepsCaseWithoutTags() {
        assertEquals("Fake Sports Net", FeedNames.parse("Fake Sports Net FHD").display)
        assertEquals("Fake Sports Net", FeedNames.parse("Fake Sports Net [4K] (Backup)").display)
    }

    // ---------------------------------------------------------------- groups

    @Test fun groupsDuplicatesWithinOneSection() {
        val a = ch("Fakesports FHD"); val b = ch("Fakesports HD"); val c = ch("Fakesports 4K"); val d = ch("Fakesports RAW")
        val other = ch("Fakesports 2 HD"); val e = ch("Newsline HD")
        val gs = FeedGrouping.groups(listOf(a, other, b, e, c, d))
        assertEquals(3, gs.size)
        assertEquals(listOf(a, b, c, d), gs[0].members)
        assertEquals(listOf(other), gs[1].members)
        assertEquals(listOf(e), gs[2].members)
    }

    @Test fun neverGroupsAcrossSections() {
        val a = ch("Fakesports HD", "c1"); val b = ch("Fakesports FHD", "c2")
        assertTrue(FeedGrouping.groups(listOf(a, b)).all { it.size == 1 })
    }

    @Test fun differentCountriesNeverMergeAndABareNameStaysAlone() {
        val us1 = ch("Fakesports US HD"); val us2 = ch("Fakesports US FHD"); val uk = ch("Fakesports UK HD"); val bare = ch("Fakesports HD")
        val gs = FeedGrouping.groups(listOf(us1, uk, us2, bare))
        assertEquals(listOf(us1, us2), gs.single { it.size == 2 }.members)
        assertEquals(3, gs.size)
    }

    @Test fun collapseKeepsOneEntryPerGroupAndAStableId() {
        val a = ch("Fakesports FHD"); val b = ch("Fakesports HD", epg = "fake.epg"); val n = ch("Newsline")
        val (sections, multi) = FeedGrouping.collapse(listOf(CategoryGroup(Category("c1", "Sports"), listOf(a, b, n))))
        val list = sections.single().channels
        assertEquals(listOf(a.streamId, n.streamId), list.map { it.streamId })
        assertEquals("Fakesports", list[0].name)
        assertEquals("fake.epg", list[0].epgId) // borrowed from a sibling
        assertEquals(listOf(a, b), multi.getValue(a.streamId).members)
        assertFalse(multi.containsKey(n.streamId))
    }

    @Test fun sectionWithNoDuplicatesIsUntouched() {
        val s = CategoryGroup(Category("c1", "News"), listOf(ch("Newsline"), ch("Weather Now")))
        val (out, multi) = FeedGrouping.collapse(listOf(s))
        assertTrue(out.single() === s)
        assertTrue(multi.isEmpty())
    }

    // ---------------------------------------------------------------- ranking

    @Test fun rankingPutsCleanFirstThenLinesThenBitrate() {
        val sd = ch("X SD"); val hd = ch("X HD"); val fhd = ch("X FHD"); val uhd = ch("X 4K"); val fresh = ch("X RAW")
        val recs = mapOf(
            sd.streamId to FeedRecord(height = 576, bps = 2_000_000, watchSec = 600),
            hd.streamId to FeedRecord(height = 1080, bps = 4_000_000, watchSec = 600),
            fhd.streamId to FeedRecord(height = 1080, bps = 8_000_000, watchSec = 600),
            uhd.streamId to FeedRecord(height = 2160, bps = 20_000_000, stalls = 3, watchSec = 600),
        )
        val ranked = FeedRanking.rank(listOf(sd, hd, fhd, uhd, fresh)) { recs[it] }
        assertEquals(listOf(fhd, hd, sd, fresh, uhd), ranked)
    }

    @Test fun fewerStallsPerHourRankBetterAmongStalledFeeds() {
        val a = ch("Y HD"); val b = ch("Y FHD")
        val recs = mapOf(a.streamId to FeedRecord(height = 720, stalls = 1, watchSec = 3600), b.streamId to FeedRecord(height = 1080, stalls = 4, watchSec = 3600))
        assertEquals(listOf(a, b), FeedRanking.rank(listOf(b, a)) { recs[it] })
    }

    @Test fun nothingMeasuredKeepsProviderOrder() {
        val a = ch("Z HD"); val b = ch("Z FHD"); val c = ch("Z 4K")
        assertEquals(listOf(a, b, c), FeedRanking.rank(listOf(a, b, c)) { null })
    }

    @Test fun manualPickAlwaysWinsWhileItExists() {
        val a = ch("Q HD"); val b = ch("Q FHD")
        val g = FeedGroup("c1|Q", listOf(a, b))
        val recs = mapOf(b.streamId to FeedRecord(height = 1080, watchSec = 60))
        assertEquals(b, FeedRanking.choose(g, null) { recs[it] })
        assertEquals(a, FeedRanking.choose(g, a.streamId) { recs[it] })
        assertEquals(b, FeedRanking.choose(g, "gone") { recs[it] }) // a pick that left the lineup
    }

    // ---------------------------------------------------------------- records and bounds

    @Test fun recordRoundTripsAndDecays() {
        val r = FeedRecord(1080, 59.94f, "H.264", 8_000_000, 2, 600, 123)
        assertEquals(r, FeedRecord.decode(r.encode()))
        assertNull(FeedRecord.decode("garbage"))
        assertNull(FeedRecord.decode(null))
        val decayed = FeedRecord(stalls = 10, watchSec = FeedRecord.DECAY_AFTER_SEC).plus(720, 25f, null, 0, 0, 100, 5)
        assertEquals(5, decayed.stalls)
        assertTrue(decayed.watchSec < FeedRecord.DECAY_AFTER_SEC)
        assertEquals(720, decayed.height)
        assertEquals(5L, decayed.seen)
    }

    @Test fun badges() {
        assertNull(FeedRecord.qualityBadge(0))
        assertEquals("SD", FeedRecord.qualityBadge(576))
        assertEquals("HD", FeedRecord.qualityBadge(720))
        assertEquals("FHD", FeedRecord.qualityBadge(1080))
        assertEquals("4K", FeedRecord.qualityBadge(2160))
    }

    @Test fun bookIsBoundedAndEvictsLeastRecentlySeen() {
        val b = FeedBook(maxRecords = 50, maxPicks = 10)
        repeat(500) { b.put("$it", FeedRecord(height = 720, seen = it.toLong())) }
        assertEquals(50, b.recordCount)
        assertNull(b.record("0"))
        assertEquals(720, b.record("499")!!.height)
        // Touching an old one keeps it through the next evictions.
        b.record("450"); repeat(49) { b.put("x$it", FeedRecord()) }
        assertEquals(720, b.record("450")!!.height)
        repeat(100) { b.setPick("g$it", "$it") }
        assertEquals(10, b.pickCount)
        assertNull(b.pick("g0"))
        b.setPick("g99", null); assertNull(b.pick("g99"))
    }

    @Test fun realBoundsAreSmall() {
        // 400 records and 200 picks at their longest keys: under 192 KB on disk, and far less in practice.
        val worst = FeedRecord(2160, 119.88f, "H.265HEVCXXXXXXX", Long.MAX_VALUE, Int.MAX_VALUE, Int.MAX_VALUE, Long.MAX_VALUE).encode()
        assertTrue(worst.length <= 100)
        assertTrue(FeedBook.MAX_RECORDS * (worst.length + FeedBook.MAX_KEY) + FeedBook.MAX_PICKS * 2 * FeedBook.MAX_KEY < 192 * 1024)
    }

    // ---------------------------------------------------------------- one watch

    @Test fun watchCountsOnlyRealStalls() {
        val w = FeedWatch("7")
        w.rebuffer(1_000) // the first buffering, before any picture: not a stall
        assertEquals(0, w.stalls)
        assertFalse(w.worthKeeping(1_500))
        w.ready(2_000); w.sample(1080, 59.94f, "H.264 (AVC)", 7_000_000)
        w.seeked(3_000); w.rebuffer(4_000) // right after the viewer's own seek
        assertEquals(0, w.stalls)
        w.rebuffer(9_000)
        assertEquals(1, w.stalls)
        assertEquals(8, w.watchSec(10_000))
        assertTrue(w.worthKeeping(10_000))
        // A feed that never played is kept as a failure, so it ranks last.
        val dead = FeedWatch("8"); dead.failed()
        assertTrue(dead.worthKeeping(0))
        assertEquals(1, dead.stalls)
    }

    /** Review M4: a favorite (or recent) saved on a non-first feed vanished once grouping kept only head ids. */
    @Test fun favoritesOnAnyFeedFollowTheGroup() {
        val a = ch("Fakesports HD"); val b = ch("Fakesports FHD"); val other = ch("Other News")
        val (sections, multi) = FeedGrouping.collapse(listOf(CategoryGroup(Category("c1", "Sports"), listOf(a, b, other))))
        val visible = sections.flatMap { it.channels }.map { it.streamId }.toSet()
        val memberToHead = multi.values.flatMap { g -> g.members.map { it.streamId to g.members.first().streamId } }.toMap()
        val favs = listOf(b.streamId, other.streamId, a.streamId)
        assertTrue(b.streamId !in visible) // the 1.16.1 filter dropped it here
        val shown = FeedGrouping.toHeads(favs, memberToHead::get).filter { it in visible }
        assertEquals(listOf(a.streamId, other.streamId), shown) // once, in the first position it was saved
        assertEquals(listOf(b.streamId to a.streamId), FeedGrouping.moves(favs, memberToHead::get))
    }
}
