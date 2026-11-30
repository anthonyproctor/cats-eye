package me.proctor.shieldplayer

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 1.14 What's new: the baseline, the diff, 7-day expiry, hidden prefixes, opened items, and the caps. */
class WhatsNewTest {
    private val day = 24 * 3600 * 1000L
    private fun lib(live: Map<Pair<String, String>, List<String>>, movies: List<String> = emptyList()) = LibraryData(
        live.map { (cat, ids) -> CategoryGroup(Category(cat.first, cat.second), ids.map { Channel(it, "Ch $it", cat.first, null, null, null) }) },
        movies.mapIndexed { i, n -> Category("m$i", n) }, emptyList(), emptyList(), emptyList())

    private val base = lib(mapOf(("1" to "US| News") to listOf("a", "b"), ("2" to "US| Sports") to listOf("c")), listOf("Action"))

    @Test fun firstLoadBadgesNothing() {
        val s = WhatsNew.diff(WhatsNew.EMPTY, WhatsNew.catalogOf(base), 1000)
        assertTrue(s.baseline)
        assertTrue(s.entries.isEmpty())
        // The same catalog again: still nothing.
        assertTrue(WhatsNew.diff(s, WhatsNew.catalogOf(base), 2000).entries.isEmpty())
    }

    @Test fun newSectionsAndChannelsAreFound() {
        val s0 = WhatsNew.diff(WhatsNew.EMPTY, WhatsNew.catalogOf(base), 0)
        val next = lib(mapOf(("1" to "US| News") to listOf("a", "b", "d"), ("2" to "US| Sports") to listOf("c"),
            ("9" to "US| Winter Games") to listOf("o1", "o2")), listOf("Action", "Holiday Movies"))
        val s1 = WhatsNew.diff(s0, WhatsNew.catalogOf(next), 5 * day)
        val keys = s1.entries.map { it.type + ":" + it.key }.toSet()
        assertEquals(setOf("sec:l:us| winter games", "sec:m:holiday movies", "ch:d"), keys) // o1, o2 come under their new section
        assertTrue(s1.entries.all { it.at == 5 * day })
        // A later load doesn't re-date or duplicate them.
        val s2 = WhatsNew.diff(s1, WhatsNew.catalogOf(next), 6 * day)
        assertEquals(s1.entries, s2.entries)
    }

    @Test fun entriesExpireAfterSevenDaysAndWhenOpened() {
        val s0 = WhatsNew.diff(WhatsNew.EMPTY, WhatsNew.catalogOf(base), 0)
        val next = lib(mapOf(("1" to "US| News") to listOf("a", "b", "d", "e"), ("2" to "US| Sports") to listOf("c")))
        val s1 = WhatsNew.diff(s0, WhatsNew.catalogOf(next), day)
        assertEquals(2, WhatsNew.live(s1, day + 6 * day).size)
        assertEquals(0, WhatsNew.live(s1, day + 7 * day).size)
        assertEquals(0, WhatsNew.diff(s1, WhatsNew.catalogOf(next), day + 8 * day).entries.size) // dropped on the next load
        val opened = WhatsNew.opened(s1, "ch", "d")
        assertEquals(listOf("e"), opened.entries.map { it.key })
    }

    @Test fun aSectionThatBlinksOutIsntNewWhenItComesBack() {
        val s0 = WhatsNew.diff(WhatsNew.EMPTY, WhatsNew.catalogOf(base), 0)
        val without = lib(mapOf(("1" to "US| News") to listOf("a", "b")))
        val s1 = WhatsNew.diff(s0, WhatsNew.catalogOf(without), day)
        assertTrue(WhatsNew.diff(s1, WhatsNew.catalogOf(base), 2 * day).entries.isEmpty())
    }

    @Test fun newSectionsUnderAHiddenPrefixAreRecordedButHidden() {
        // The diff records them (Recently added lists them dimmed); the badge rule asks the lineup, which hides them.
        val s0 = WhatsNew.diff(WhatsNew.EMPTY, WhatsNew.catalogOf(base), 0)
        val next = lib(mapOf(("1" to "US| News") to listOf("a", "b"), ("2" to "US| Sports") to listOf("c"), ("7" to "AR - Ramadan") to listOf("r1")))
        val s1 = WhatsNew.diff(s0, WhatsNew.catalogOf(next), day)
        val e = s1.entries.single()
        assertEquals("l:ar - ramadan", e.key)
        val rules = Lineup.NONE.withPrefix("AR", true)
        val badged = WhatsNew.live(s1, day).filter { it.type == "sec" && !rules.hidesSection(it.key[0], it.name) }
        assertTrue(badged.isEmpty())
        // Show from Recently added brings just that one back.
        assertTrue(!rules.withSection('l', e.name, false).hidesSection('l', e.name))
    }

    @Test fun customGroupsAreNotTheProvidersAndDontCount() {
        val s0 = WhatsNew.diff(WhatsNew.EMPTY, WhatsNew.catalogOf(base), 0)
        val withGroup = base.copy(live = base.live + CategoryGroup(Category(ChannelEdits.CUSTOM_PREFIX + "g1", "My Picks"), listOf(Channel("a", "Ch a", "1", null, null, null))))
        assertTrue(WhatsNew.diff(s0, WhatsNew.catalogOf(withGroup), day).entries.isEmpty())
    }

    @Test fun capsHold() {
        val big = lib(mapOf(("1" to "US| All") to (0 until WhatsNew.MAX_SEEN_CHANNELS + 500).map { "c$it" }))
        val s0 = WhatsNew.diff(WhatsNew.EMPTY, WhatsNew.catalogOf(big), 0)
        assertEquals(WhatsNew.MAX_SEEN_CHANNELS, s0.channels.size)
        // Past the cap nothing storms in as new on the next load.
        assertTrue(WhatsNew.diff(s0, WhatsNew.catalogOf(big), day).entries.isEmpty())
        // Many genuinely new channels: the list is capped.
        val small = WhatsNew.diff(WhatsNew.EMPTY, WhatsNew.catalogOf(base), 0)
        val flood = lib(mapOf(("1" to "US| News") to (0 until 2_000).map { "n$it" }))
        assertEquals(WhatsNew.MAX_NEW, WhatsNew.diff(small, WhatsNew.catalogOf(flood), day).entries.size)
        // Merge keeps current ids first and evicts the oldest past the cap.
        assertEquals(10, WhatsNew.merge(LongArray(6) { it.toLong() }, LongArray(10) { 100L + it }, 10).size)
        assertTrue(WhatsNew.merge(LongArray(6) { it.toLong() }, LongArray(10) { 100L + it }, 10).toList().containsAll((0L..5L).toList()))
    }

    @Test fun storageFormatsRoundTrip() {
        val s0 = WhatsNew.diff(WhatsNew.EMPTY, WhatsNew.catalogOf(base), 0)
        val s1 = WhatsNew.diff(s0, WhatsNew.catalogOf(lib(mapOf(("3" to "Olympics") to listOf("o")))), day)
        val (b, e) = WhatsNew.parseEntries(WhatsNew.entriesJson(s1))
        assertTrue(b)
        assertEquals(s1.entries, e)
        assertArrayEquals(s1.channels, WhatsNew.unpack(WhatsNew.pack(s1.channels), WhatsNew.MAX_SEEN_CHANNELS))
        assertEquals(false to emptyList<WhatsNew.Entry>(), WhatsNew.parseEntries("not json"))
    }

    /** Review M7: Recently added listed new adult sections and adult channels by name to every profile. */
    @Test fun adultEntriesStayBehindThePin() {
        val e = listOf(
            WhatsNew.Entry("sec", "l:for adults", "FOR ADULTS", null, 1),
            WhatsNew.Entry("ch", "9", "Late Night Channel", "l:xxx premium", 1),
            WhatsNew.Entry("sec", "l:us| winter games", "US| WINTER GAMES", null, 1),
            WhatsNew.Entry("ch", "10", "Metro News", "l:news", 1),
            WhatsNew.Entry("sec", "s:adult swim", "Adult Swim", null, 1),
        )
        assertEquals(listOf("US| WINTER GAMES", "Metro News", "Adult Swim"), WhatsNew.forViewer(e, showAdult = false).map { it.name })
        assertEquals(e, WhatsNew.forViewer(e, showAdult = true))
    }
}
