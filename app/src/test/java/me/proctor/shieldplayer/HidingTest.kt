package me.proctor.shieldplayer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 1.14 Hide and show: prefixes, section rules, new sections under a hidden prefix, storage. */
class HidingTest {
    @Test fun prefixesAsProvidersWriteThem() {
        assertEquals("US", SectionPrefix.of("US| News"))
        assertEquals("UK", SectionPrefix.of("UK | Sport"))
        assertEquals("AR", SectionPrefix.of("AR - Movies"))
        assertEquals("FR", SectionPrefix.of("FR: Films"))
        assertEquals("EN", SectionPrefix.of("|EN| Drama"))
        assertEquals("DE", SectionPrefix.of("[DE] Kino"))
        assertEquals("AR", SectionPrefix.of("ar- Aflam"))
        assertEquals("PT", SectionPrefix.of("PT – Novelas"))
        // Not prefixes.
        assertNull(SectionPrefix.of("Sci-Fi"))
        assertNull(SectionPrefix.of("X-Men Collection"))
        assertNull(SectionPrefix.of("NEWS"))
        assertNull(SectionPrefix.of("NFL | Games")) // a league, not a country
        assertNull(SectionPrefix.of("4K | Movies"))
        assertNull(SectionPrefix.of("USA TODAY"))
        assertNull(SectionPrefix.of("UK|")) // nothing after the separator
    }

    @Test fun detectionCountsWhatThisLineupHas() {
        val live = listOf("US| News", "US| Sports", "AR - News", "AR - Sports", "AR - Kids", "FR: Sport", "CSI: Miami", "NEWS")
        val movies = listOf("FR: Films", "US| Action")
        val shows = listOf("AR - Series")
        val d = SectionPrefix.detect(live, movies, shows)
        assertEquals(listOf("AR", "US", "FR"), d.map { it.prefix })
        val ar = d.first()
        assertEquals(3, ar.live); assertEquals(0, ar.movies); assertEquals(1, ar.shows)
        assertTrue(d.none { it.prefix == "CSI" }) // only one section: not offered in bulk
    }

    @Test fun sectionsHideByKindPrefixAndOldRules() {
        var r = Lineup.NONE
        r = r.withSection('l', "US| News", true)
        assertTrue(r.hidesSection('l', "US| News"))
        assertTrue(r.hidesSection('l', "  us| news ")) // trimmed, any case
        assertFalse(r.hidesSection('m', "US| News")) // a Movies section of the same name stays
        r = r.withSection('l', "US| News", false)
        assertFalse(r.hidesSection('l', "US| News"))
        // The old lineup rules still apply to every kind.
        val old = Lineup.NONE.copy(hiddenCategories = setOf(Lineup.key("KIDS")))
        assertTrue(old.hidesSection('m', "KIDS"))
        assertFalse(old.withSection('m', "KIDS", false).hidesSection('m', "KIDS")) // Show lifts it
    }

    @Test fun aHiddenPrefixAlsoHidesSectionsAddedLater() {
        val r = Lineup.NONE.withPrefix("ar", true)
        assertTrue(r.hidesSection('l', "AR - News"))
        assertTrue(r.hidesSection('m', "AR - Aflam"))
        // A section the provider adds next month, never seen before:
        assertTrue(r.hidesSection('l', "AR - World Cup 2026"))
        assertTrue(r.hidesSection('s', "|AR| Ramadan Series"))
        assertFalse(r.hidesSection('l', "US| News"))
        assertFalse(r.hidesSection('l', "ARENA FOOTBALL")) // no separator: not under AR
    }

    @Test fun showingOneSectionUnderAHiddenPrefix() {
        var r = Lineup.NONE.withPrefix("AR", true).withSection('l', "AR - Sports", false)
        assertFalse(r.hidesSection('l', "AR - Sports"))
        assertTrue(r.hidesSection('l', "AR - News"))
        // Hiding the prefix again starts clean.
        r = r.withPrefix("AR", false).withPrefix("AR", true)
        assertTrue(r.hidesSection('l', "AR - Sports"))
    }

    @Test fun rulesRoundTripAndAreBounded() {
        val r = Lineup.NONE.copy(hiddenLanguages = setOf("fr")).withSection('s', "UK | Drama", true).withPrefix("AR", true)
            .withPrefix("US", true).withSection('l', "US| Sports", false)
        assertEquals(r, Lineup.parse(r.toJson(), r.hideJson()))
        // An older TV's record (no new fields) still parses.
        assertEquals(setOf("kids"), Lineup.parse("""{"cats":["kids"],"langs":[],"only":null}""").hiddenCategories)
        val many = (0 until 5_000).joinToString(",") { "\"l:s$it\"" }
        assertEquals(Lineup.MAX_SECTIONS, Lineup.parse(null, """{"secs":[$many]}""").hiddenSections.size)
        var p = Lineup.NONE
        for (i in 0 until 500) p = p.withPrefix("P$i", true)
        assertEquals(Lineup.MAX_PREFIXES, p.hiddenPrefixes.size)
    }

    @Test fun hiddenListForSettings() {
        val r = Lineup.NONE.withPrefix("AR", true).withSection('l', "US| News", true).copy(hiddenCategories = setOf("kids"))
        val items = HiddenList.of(r, mapOf("l:us| news" to "US| News"), mapOf("42" to "Shopping 24"))
        assertEquals(listOf(HiddenItem.Kind.PREFIX, HiddenItem.Kind.SECTION, HiddenItem.Kind.OLD_CATEGORY, HiddenItem.Kind.CHANNEL), items.map { it.kind })
        assertEquals("US| News", items[1].label)
        assertEquals("Shopping 24", items[3].label)
    }

    /** What a 1.13 TV does when it saves its lineup: parse the old three fields and replace the whole record. */
    private fun oldClientWrite(rulesRecord: String?, hideKids: Boolean): String {
        val m = me.proctor.shieldplayer.sync.Json.parseObj(rulesRecord)
        val cats = ((m?.get("cats") as? List<*>)?.mapNotNull { it as? String }.orEmpty() + if (hideKids) listOf("kids") else emptyList()).toSet()
        return me.proctor.shieldplayer.sync.Json.obj("cats" to cats.sorted(), "langs" to emptyList<String>(), "only" to null)
    }

    @Test fun anOlderTvSavingItsLineupDoesntWipeTheNewHideRules() {
        val r = Lineup.NONE.withPrefix("AR", true).withSection('l', "US| News", true).withSection('l', "AR - Sports", false)
        var rules = r.toJson(); val hide = r.hideJson()
        // The rules record is exactly the old shape, so the older TV loses nothing it knew about...
        assertFalse(rules.contains("secs") || rules.contains("pfx"))
        // ...and its whole-record write never touches the hide record.
        rules = oldClientWrite(rules, hideKids = true)
        val after = Lineup.parse(rules, hide)
        assertTrue(after.hidesSection('l', "AR - News"))
        assertTrue(after.hidesSection('l', "US| News"))
        assertFalse(after.hidesSection('l', "AR - Sports"))
        assertTrue(after.hidesSection('m', "KIDS")) // the older TV's own change still lands
        // A 1.14 pre-release that kept the new sets in the rules record: read from there until a hide record exists.
        val legacy = """{"cats":[],"langs":[],"only":null,"secs":["l:us| news"],"pfx":["AR"]}"""
        assertTrue(Lineup.parse(legacy).hidesSection('l', "AR - News"))
        assertTrue(Lineup.parse(legacy, null).hidesSection('l', "US| News"))
    }

    // ---------------------------------------------------------------- 1.48: showing a section by hand under English only

    @Test fun aSectionShownByHandBeatsEnglishOnly() {
        val on = Lineup.englishOnly(Lineup.NONE.withSection('l', "US| News", true))
        assertTrue(on.hidesSection('l', "FR | Sports")); assertTrue(on.hidesSection('m', "FR | Sports"))
        val r = on.withSection('l', "FR | Sports", false)
        assertFalse("Show selected shows it", r.hidesSection('l', "FR | Sports"))
        assertTrue("the Movies section of that name is another one", r.hidesSection('m', "FR | Sports"))
        assertTrue(r.hidesSection('l', "FR | Cinema"))
        assertEquals("kept", r, Lineup.parse(r.toJson(), r.hideJson(), r.showJson()))
        assertTrue("hiding it again works", r.withSection('l', "FR | Sports", true).hidesSection('l', "FR | Sports"))
        // Off gives back exactly what it hid, and on again keeps the exception.
        val off = r.copy(keepOnly = null)
        assertFalse(off.hidesSection('l', "FR | Cinema")); assertTrue("hidden by hand, so still hidden", off.hidesSection('l', "US| News"))
        assertFalse(Lineup.englishOnly(off).hidesSection('l', "FR | Sports"))
    }

    /** Upgrade: 1.47 kept "shown" sections for a hidden prefix, and English only hid them all the same. Nothing changes until someone asks. */
    @Test fun anUpgradeShowsNothingNew() {
        val rules = """{"cats":[],"langs":["de"],"only":"en"}"""; val hide = """{"v":1,"secs":[],"pfx":["FR"],"show":["l:fr | sports"]}"""
        val r = Lineup.parse(rules, hide, null)
        assertTrue(r.hidesSection('l', "FR | Sports")); assertTrue(r.hidesSection('s', "DE | Krimi"))
        assertEquals("and what's written back is what was there", hide, r.hideJson())
        assertFalse(r.withSection('l', "FR | Sports", false).hidesSection('l', "FR | Sports"))
    }

    @Test fun hiddenNowListsTheLanguageRules() {
        val r = Lineup.englishOnly(Lineup.NONE).copy(hiddenLanguages = setOf("fr"))
        val l = HiddenList.of(r, emptyMap(), emptyMap())
        assertEquals(listOf(HiddenItem.Kind.ONLY, HiddenItem.Kind.LANGUAGE), l.map { it.kind })
        assertEquals("Everything not in English", l[0].label)
    }

    @Test fun perAccountChannelEditsMoveIntoEveryProfile() {
        val prefs = HashMap<String, String>()
        val legacy = ChannelEdits().withHidden("42", true).withName("7", "Local News").withGroup("Picks", "g1").toJson()
        prefs["acct"] = legacy
        prefs["acct/p2"] = ChannelEdits().withHidden("99", true).toJson() // a profile that already has its own keeps them
        prefs["other"] = "untouched"
        val n = ChannelEditStore.migrate({ prefs[it] }, { k, v -> prefs[k] = v }, { prefs.remove(it) }, "acct", listOf("p1", "p2", "p3"))
        assertEquals(2, n)
        assertEquals(null, prefs["acct"]) // retired
        for (p in listOf("p1", "p3")) {
            val e = ChannelEdits.parse(prefs["acct/$p"])
            assertTrue("42" in e.hidden); assertEquals("Local News", e.renamed["7"]); assertEquals("Picks", e.groups.single().name)
        }
        assertEquals(setOf("99"), ChannelEdits.parse(prefs["acct/p2"]).hidden)
        assertEquals("untouched", prefs["other"])
        // Running again does nothing; no profiles yet means the old edits wait.
        assertEquals(0, ChannelEditStore.migrate({ prefs[it] }, { k, v -> prefs[k] = v }, { prefs.remove(it) }, "acct", listOf("p1")))
        prefs["acct2"] = legacy
        assertEquals(0, ChannelEditStore.migrate({ prefs[it] }, { k, v -> prefs[k] = v }, { prefs.remove(it) }, "acct2", emptyList()))
        assertEquals(legacy, prefs["acct2"])
        // Afterwards each profile's edits are its own.
        prefs["acct/p1"] = ChannelEdits.parse(prefs["acct/p1"]).withHidden("42", false).toJson()
        assertTrue("42" in ChannelEdits.parse(prefs["acct/p3"]).hidden)
    }

    /** Review M3: Hide this channel on a grouped entry stored only the head; the next feed became the entry. */
    @Test fun hidingAGroupedEntryHidesEveryFeed() {
        var n = 0
        fun ch(name: String) = Channel("f${n++}", name, "c1", null)
        val hd = ch("Fakesports HD"); val fhd = ch("Fakesports FHD"); val raw = ch("Fakesports RAW"); val news = ch("Other News")
        val section = CategoryGroup(Category("c1", "Sports"), listOf(hd, fhd, raw, news))
        fun groupOf(id: String) = FeedGrouping.groups(section.channels).first { g -> g.members.any { it.streamId == id } }.members.map { it.streamId }
        val head = FeedGrouping.collapse(listOf(section)).first[0].channels.first()
        val edits = ChannelEdits().withHiddenAll(groupOf(head.streamId), true)
        val after = FeedGrouping.collapse(edits.apply(listOf(section))).first.flatMap { it.channels }.map { it.name }
        assertEquals(listOf("Other News"), after) // 1.16.1 left "Fakesports" on screen (the FHD feed as the new head)
        // Settings > Hidden lists it once, and Show brings every feed back.
        val listed = HiddenList.collapseFeeds(edits.hidden.associateWith { id -> section.channels.first { it.streamId == id }.name }, ::groupOf)
        assertEquals(mapOf(hd.streamId to "Fakesports"), listed)
        assertTrue(edits.withHiddenAll(groupOf(hd.streamId), false).hidden.isEmpty())
    }
}

/** Living room review #17: language words count as a country or language; the checklist's words. */
class HiddenChecklistWordsTest {
    @Test fun languageWordsAnywhereInTheName() {
        assertEquals("ENGLISH", SectionPrefix.of("ENGLISH"))
        assertEquals("ENGLISH", SectionPrefix.of("ENGLISH (UK)"))
        assertEquals("FRENCH", SectionPrefix.of("FRENCH"))
        assertEquals("SPANISH", SectionPrefix.of("Movies Spanish"))
        assertEquals("CHINESE", SectionPrefix.of("CHINESE"))
        assertEquals("FR", SectionPrefix.of("FR: French Films")) // a code prefix still wins
        assertNull(SectionPrefix.of("Frenchie Comedy")) // whole words only
        assertNull(SectionPrefix.of("NEWS"))
        val d = SectionPrefix.detect(listOf("ENGLISH", "ENGLISH (UK)", "FRENCH", "SPANISH", "CHINESE", "NEWS"), emptyList(), emptyList())
        assertEquals(setOf("ENGLISH", "FRENCH", "SPANISH", "CHINESE"), d.map { it.prefix }.toSet())
        assertEquals(2, d.first { it.prefix == "ENGLISH" }.total)
        // With languages found, the intro never claims there are none.
        assertTrue(!HiddenWords.prefixIntro(d.size).contains("No country"))
        // Hiding the ENGLISH group hides both English sections and nothing else.
        val r = Lineup.NONE.withPrefix("ENGLISH", true)
        assertTrue(r.hidesSection('l', "ENGLISH (UK)") && r.hidesSection('l', "ENGLISH"))
        assertTrue(!r.hidesSection('l', "FRENCH") && !r.hidesSection('l', "NEWS"))
    }

    @Test fun confirmationNamesWhatWasHiddenAndActionsFitWhatIsTicked() {
        assertEquals("Hidden: French. Show brings it back.", HiddenWords.confirm(listOf("FRENCH"), true))
        assertEquals("Hidden: French and Spanish. Show brings them back.", HiddenWords.confirm(listOf("FRENCH", "SPANISH"), true))
        assertTrue(HiddenWords.confirm(listOf("A", "B", "C", "D"), true).contains("2 more"))
        // "Show selected" is offered only for ticked sections that are hidden.
        val hidden = setOf('l' to "GREEK")
        assertEquals(1 to 0, HiddenWords.actions(listOf('l' to "FRENCH")) { it in hidden })
        assertEquals(1 to 1, HiddenWords.actions(listOf('l' to "FRENCH", 'l' to "GREEK")) { it in hidden })
    }
}
