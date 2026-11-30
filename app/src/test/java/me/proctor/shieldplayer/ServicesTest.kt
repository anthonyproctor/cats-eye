package me.proctor.shieldplayer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Fake titles and fake TMDB fixtures only. No key, no network. */
class ServicesTest {
    private fun spec(svc: String, tv: Boolean, mode: Services.Mode) =
        Services.ListSpec(svc, tv, mode, if (mode == Services.Mode.ORIGINALS) "213" else "8", if (mode == Services.Mode.ON_NOW) "US" else null)
    private fun list(svc: String, tv: Boolean, mode: Services.Mode, total: Int, vararg e: Services.Entry) =
        spec(svc, tv, mode) to Services.Fetched("x", total, e.toList())
    private fun e(id: Long, t: String, y: Int?, alt: String? = null) = Services.Entry(id, t, alt, y)

    // ---------------------------------------------------------------- normalization

    @Test fun normalizesProviderNoise() {
        val want = "the glass orchard"
        listOf("The Glass Orchard", "EN - The Glass Orchard", "EN| The Glass Orchard", "|EN| The Glass Orchard", "The Glass Orchard (2021)",
            "The Glass Orchard [4K]", "The Glass Orchard 4K", "THE GLASS ORCHARD", "Glass Orchard, The", "The Glass  Orchard!", "4K - The Glass Orchard",
            "The Glass Orchard - 2021", "The Glass Orchard (MULTI-SUB)").forEach { assertEquals(it, want, TitleNorm.norm(it)) }
    }

    @Test fun normalizesAccentsAmpersandsAndApostrophes() {
        assertEquals("cafe noir and sons", TitleNorm.norm("Café Noir & Sons"))
        assertEquals("marlows run", TitleNorm.norm("Marlow’s Run"))
        assertEquals("marlows run", TitleNorm.norm("Marlow's Run"))
        assertEquals("pinata 2", TitleNorm.norm("Piñata 2"))
    }

    @Test fun keepsMeaningfulPartsSoNearMissesStayApart() {
        // A colon is part of a title, never a provider prefix.
        assertEquals("fbx miami", TitleNorm.norm("FBX: Miami"))
        assertFalse(TitleNorm.norm("Lanternfall") == TitleNorm.norm("Lanternfall 2"))
        assertFalse(TitleNorm.norm("The Quiet Harbor") == TitleNorm.norm("Quiet Harbor"))
        assertFalse(TitleNorm.norm("Night Shift") == TitleNorm.norm("Nightshift"))
        assertFalse(TitleNorm.norm("Ember Coast: Origins") == TitleNorm.norm("Ember Coast"))
        assertEquals("", TitleNorm.norm("   "))
    }

    // ---------------------------------------------------------------- matching

    @Test fun matchesTitlePlusYearWithinOne() {
        val lists = listOf(list("netflix", false, Services.Mode.ORIGINALS, 3, e(1, "The Glass Orchard", 2021), e(2, "Copper Lanes", 2019)))
        val items = listOf(
            Services.Item("m:a", false, "EN - The Glass Orchard", 2021),
            Services.Item("m:b", false, "Copper Lanes", 2020), // festival year vs release year: one apart is fine
            Services.Item("m:c", false, "Copper Lanes", 2023), // too far
        )
        val r = Services.match(lists, items)
        assertEquals(setOf("m:a", "m:b"), r.keys("netflix", Services.Mode.ORIGINALS))
    }

    @Test fun remakeWithTheSameTitleAndADifferentYearDoesNotMatch() {
        val lists = listOf(list("netflix", false, Services.Mode.ORIGINALS, 1, e(7, "Harbor Lights", 2022)))
        val items = listOf(Services.Item("m:old", false, "Harbor Lights", 1987), Services.Item("m:new", false, "Harbor Lights", 2022))
        assertEquals(setOf("m:new"), Services.match(lists, items).keys("netflix", Services.Mode.ORIGINALS))
    }

    @Test fun noYearMatchesOnlyAnUnambiguousTitle() {
        val lists = listOf(
            list("netflix", true, Services.Mode.ORIGINALS, 3, e(1, "Saltmarsh", 2018), e(2, "Paper Kings", 2016), e(3, "Paper Kings", 2024)),
        )
        val items = listOf(Services.Item("s:1", true, "Saltmarsh", null), Services.Item("s:2", true, "Paper Kings", null))
        assertEquals(setOf("s:1"), Services.match(lists, items).keys("netflix", Services.Mode.ORIGINALS))
    }

    @Test fun moviesNeverMatchShows() {
        val lists = listOf(list("netflix", true, Services.Mode.ORIGINALS, 1, e(1, "Saltmarsh", 2018)))
        assertTrue(Services.match(lists, listOf(Services.Item("m:1", false, "Saltmarsh", 2018))).keys.isEmpty())
    }

    @Test fun originalTitleMatchesToo() {
        val lists = listOf(list("netflix", true, Services.Mode.ORIGINALS, 1, e(1, "The Paper Heist", 2017, alt = "El Golpe de Papel")))
        assertEquals(setOf("s:9"), Services.match(lists, listOf(Services.Item("s:9", true, "El Golpe de Papel", 2017))).keys("netflix", Services.Mode.ORIGINALS))
    }

    @Test fun aTitleCanMatchSeveralServices() {
        val lists = listOf(
            list("netflix", false, Services.Mode.ON_NOW, 1, e(5, "Copper Lanes", 2019)),
            list("hulu", false, Services.Mode.ON_NOW, 1, e(5, "Copper Lanes", 2019)),
            list("prime", false, Services.Mode.ORIGINALS, 1, e(5, "Copper Lanes", 2019)),
        )
        val r = Services.match(lists, listOf(Services.Item("m:1", false, "Copper Lanes", 2019)))
        assertTrue(r.has("netflix") && r.has("hulu") && r.has("prime"))
        assertFalse(r.has("disney"))
        assertEquals(setOf("m:1"), r.keys("prime", Services.Mode.ORIGINALS))
        assertTrue(r.keys("prime", Services.Mode.ON_NOW).isEmpty())
    }

    @Test fun providerTmdbIdWinsOverTitle() {
        val lists = listOf(list("netflix", false, Services.Mode.ORIGINALS, 1, e(42, "Totally Different Name", 2020)))
        val r = Services.match(lists, listOf(Services.Item("m:1", false, "Library Name", 2011)), mapOf("m:1" to 42L))
        assertEquals(setOf("m:1"), r.keys("netflix", Services.Mode.ORIGINALS))
    }

    // ---------------------------------------------------------------- coverage

    @Test fun coverageMath() {
        val lists = listOf(
            list("netflix", false, Services.Mode.ON_NOW, 3, e(1, "Alpha Ridge", 2020), e(2, "Beta Sound", 2021), e(3, "Gamma Fields", 2022)),
            list("netflix", true, Services.Mode.ON_NOW, 2, e(4, "Delta Shore", 2015), e(5, "Echo Vale", 2016)),
        )
        val items = listOf(Services.Item("m:1", false, "Alpha Ridge", 2020), Services.Item("s:1", true, "Echo Vale", 2016),
            Services.Item("s:2", true, "Echo Vale", 2016)) // two library copies of one title count once
        val c = Services.match(lists, items).coverage.getValue("netflix")
        assertEquals(2, c.have); assertEquals(5, c.checked); assertEquals(5, c.total); assertEquals(40, c.percent)
        assertEquals(listOf("Beta Sound", "Gamma Fields", "Delta Shore"), c.missing.map { it.title })
        assertEquals("Your library has 2 of 5 Netflix titles (40%)", Services.coverageText("Netflix", c))
    }

    @Test fun coverageSaysWhenOnlyTheTopWasChecked() {
        val c = Services.Coverage(have = 1_240, checked = 2_000, total = 6_100, missing = emptyList())
        assertEquals(62, c.percent)
        assertEquals("Your library has 1,240 of the 2,000 most popular Netflix titles (62%). Netflix has 6,100 in all.", Services.coverageText("Netflix", c))
        assertEquals("Your library has 1,240 of 3,100 Netflix titles (40%)", Services.coverageText("Netflix", Services.Coverage(1_240, 3_100, 3_100, emptyList())))
        assertEquals(0, Services.Coverage(0, 0, 0, emptyList()).percent)
    }

    @Test fun missingListIsBounded() {
        val many = (1L..5_000L).map { e(it, "Fake Title $it", 2020) }.toTypedArray()
        val c = Services.match(listOf(list("netflix", false, Services.Mode.ON_NOW, 9_000, *many)), emptyList()).coverage.getValue("netflix")
        assertEquals(Services.MISSING_SHOWN, c.missing.size)
        assertEquals(5_000, c.checked); assertEquals(9_000, c.total)
    }

    // ---------------------------------------------------------------- URLs (originals and provider mode)

    @Test fun discoverUrls() {
        val api = "https://api.example.test/3"
        val tvOrig = Services.url(api, Services.ListSpec("netflix", true, Services.Mode.ORIGINALS, "213", null), 1)!!
        assertTrue(tvOrig.startsWith("$api/discover/tv?") && "with_networks=213" in tvOrig && "page=1" in tvOrig && "api_key" !in tvOrig)
        val mvOrig = Services.url(api, Services.ListSpec("prime", false, Services.Mode.ORIGINALS, "20580|210099", null), 3)!!
        assertTrue("/discover/movie?" in mvOrig && "with_companies=20580%7C210099" in mvOrig && "page=3" in mvOrig)
        val now = Services.url(api, Services.ListSpec("netflix", false, Services.Mode.ON_NOW, "8", "GB"), 2)!!
        assertTrue("with_watch_providers=8" in now && "watch_region=GB" in now && "with_watch_monetization_types=flatrate" in now)
    }

    @Test fun urlsRefuseAnythingUnchecked() {
        val api = "https://api.example.test/3"
        assertNull(Services.url(api, Services.ListSpec("x", true, Services.Mode.ORIGINALS, "213&api_key=evil", null), 1))
        assertNull(Services.url(api, Services.ListSpec("x", true, Services.Mode.ON_NOW, "8", "ZZ"), 1))
        assertNull(Services.url(api, Services.ListSpec("x", true, Services.Mode.ON_NOW, "8", null), 1))
        assertNull(Services.url(api, Services.ListSpec("x", true, Services.Mode.ORIGINALS, "213", null), 0))
        assertNull(Services.url(api, Services.ListSpec("x", true, Services.Mode.ORIGINALS, "213", null), Services.ORIGINAL_PAGES + 1))
        assertNotNull(Services.url(api, Services.ListSpec("x", true, Services.Mode.ON_NOW, "8", "US"), Services.ON_NOW_PAGES))
        assertNull(Services.url(api, Services.ListSpec("x", true, Services.Mode.ON_NOW, "8", "US"), Services.ON_NOW_PAGES + 1))
    }

    @Test fun everyServiceHasListsAndOnlyNumericSources() {
        val specs = Services.specs("US")
        Services.ALL.forEach { s ->
            assertTrue(s.id, specs.any { it.service == s.id && it.mode == Services.Mode.ON_NOW && it.tv })
            assertTrue(s.id, specs.any { it.service == s.id && it.mode == Services.Mode.ON_NOW && !it.tv })
            assertTrue(s.id, specs.any { it.service == s.id && it.mode == Services.Mode.ORIGINALS && it.tv })
        }
        specs.forEach { assertNotNull(it.name, Services.url("https://a/3", it, 1)); assertTrue(it.name.all { c -> c.isLetterOrDigit() || c == '-' || c == '_' }) }
        // The request budget per week is bounded: originals 25 pages, on-now 100 pages a list.
        assertTrue(specs.sumOf { it.maxPages } <= 2_000)
    }

    // ---------------------------------------------------------------- parsing and bounds

    @Test fun parsesAFakeDiscoverPage() {
        val body = """{"page":1,"total_pages":160,"total_results":3187,"results":[
            {"id":101,"name":"Saltmarsh","original_name":"Saltmarsh","first_air_date":"2018-04-02"},
            {"id":102,"name":"The Paper Heist","original_name":"El Golpe de Papel","first_air_date":"2017-05-02"},
            {"id":103,"name":"Adult Thing","adult":true},
            {"id":"bad","name":"Broken id"},
            {"id":104,"name":"   "},
            {"id":105,"name":"No Date\twith\u0001control"}]}"""
        val p = Services.parsePage(body, tv = true)!!
        assertEquals(3187, p.total); assertEquals(160, p.pages)
        assertEquals(listOf(101L, 102L, 105L), p.entries.map { it.id })
        assertNull(p.entries[0].alt); assertEquals("El Golpe de Papel", p.entries[1].alt)
        assertEquals(2018, p.entries[0].year); assertNull(p.entries[2].year)
        assertFalse(p.entries[2].title.contains('\t'))
        assertNull(Services.parsePage("<html>", true))
    }

    @Test fun pageIsCappedAndTitlesAreCut() {
        val results = (1..50).joinToString(",") { """{"id":$it,"title":"${"x".repeat(500)}","release_date":"2020-01-01"}""" }
        val p = Services.parsePage("""{"total_results":50,"total_pages":3,"results":[$results]}""", tv = false)!!
        assertEquals(Services.PAGE_SIZE, p.entries.size)
        assertTrue(p.entries.all { it.title.length == Services.MAX_TITLE })
        val huge = Services.parsePage("""{"total_results":99999999999,"total_pages":90000,"results":[]}""", false)!!
        assertEquals(1_000_000, huge.total); assertEquals(500, huge.pages)
    }

    @Test fun diskFormatRoundTripsAndIsBounded() {
        val f = Services.Fetched("n", 3_100, listOf(e(1, "Alpha Ridge", 2020, "Alfa"), e(2, "Beta Sound", null)))
        val back = Services.decode("n", Services.encode(f), 10)!!
        assertEquals(f.entries, back.entries); assertEquals(3_100, back.total)
        val many = Services.Fetched("n", 10, (1L..100L).map { e(it, "T$it", 2000) })
        assertEquals(7, Services.decode("n", Services.encode(many), 7)!!.entries.size)
        assertNull(Services.decode("n", "garbage", 10))
        assertNull(Services.decode("n", "", 10))
        assertEquals(1, Services.decode("n", "v1\t5\nnot\ta\tline\n3\t\tOk\t\n", 10)!!.entries.size)
    }

    @Test fun diskTrimKeepsCountAndBytesBounds() {
        val files = (1..300).map { DiskTrim.Entry("f$it.tsv", 30_000L, it.toLong()) } + DiskTrim.Entry("x.tmp", 10, 999)
        val drop = ServiceSync.trimPlan(files).toSet()
        assertTrue("x.tmp" in drop)
        val kept = files.filter { it.name !in drop }
        assertTrue(kept.size <= Services.DISK_FILES)
        assertTrue(kept.sumOf { it.bytes } <= Services.DISK_BYTES)
        assertTrue(kept.all { it.usedAt > 150 }) // newest kept
    }

    // ---------------------------------------------------------------- refresh rules

    @Test fun weeklyRefresh() {
        val now = 10_000_000_000L
        assertTrue(Services.due(null, now))
        assertTrue(Services.due(0, now))
        assertFalse(Services.due(now - Services.WEEK_MS + 1, now))
        assertTrue(Services.due(now - Services.WEEK_MS, now))
        assertTrue(Services.due(now + 2 * 24 * 3_600_000L, now)) // the clock went back: refetch
        assertFalse(Services.due(now + 60_000, now))
    }

    @Test fun backoffDoublesToTenMinutes() {
        assertEquals(0, Services.backoffMs(0))
        assertEquals(30_000, Services.backoffMs(1))
        assertEquals(60_000, Services.backoffMs(2))
        assertEquals(480_000, Services.backoffMs(5))
        assertEquals(600_000, Services.backoffMs(6))
        assertEquals(600_000, Services.backoffMs(1_000))
    }

    @Test fun batchesStayWithinTheRequestBudget() {
        val due = Services.specs("US")
        val run = Services.plan(due)
        assertTrue(run.isNotEmpty())
        assertTrue(run.sumOf { it.maxPages } <= Services.RUN_REQUESTS || run.size == 1)
        assertEquals(due.take(run.size), run)
        // A list bigger than the budget still runs on its own (never stuck).
        assertEquals(1, Services.plan(listOf(Services.ListSpec("a", true, Services.Mode.ON_NOW, "8", "US")), budget = 10).size)
    }

    @Test fun singleFlightMarksAgainInsteadOfASecondRun() {
        val f = SingleFlight()
        assertTrue(f.tryStart())
        assertFalse(f.tryStart()); assertFalse(f.tryStart()) // two triggers during the run
        assertTrue(f.finish())   // go round once more
        assertFalse(f.finish())  // done
        assertFalse(f.isRunning())
        assertTrue(f.tryStart()); f.abort(); assertTrue(f.tryStart())
    }

    @Test fun unchangedListIsNotRewritten() {
        val text = Services.encode(Services.Fetched("n", 1, listOf(e(1, "A", 2000))))
        assertFalse(Services.changed(text, text))
        assertTrue(Services.changed(null, text))
    }

    /** final-1.16.1 M3: a tab change during the 33 MB download queued a second round that downloaded it again. */
    @Test fun aQueuedRoundDoesNotDownloadAgain() {
        val flight = SingleFlight()
        var fetchedAt: Long? = null; var retryAt = 0L; var downloads = 0; var now = 1_000_000L
        fun round() { if (Services.roundDue(Services.due(fetchedAt, now), retryAt, now)) { downloads++; fetchedAt = now } }
        assertTrue(flight.tryStart())
        do {
            if (downloads == 0) assertFalse(flight.tryStart()) // the second screen's kick, mid download
            round(); now += 1_000
        } while (flight.finish())
        assertEquals(1, downloads)
        // After a failure the queued round waits for the backoff, not straight away.
        fetchedAt = null; retryAt = now + Services.backoffMs(1)
        assertFalse(Services.roundDue(Services.due(fetchedAt, now), retryAt, now))
        assertTrue(Services.roundDue(Services.due(fetchedAt, retryAt), retryAt, retryAt))
    }

    /** final-1.16.1 M4: Wikipedia lists are written up to 3,000 films but were read back capped at 500. */
    @Test fun wikiListsReadBackWhole() {
        val spec = WikiOriginals.spec("netflix")
        val entries = (1..1_200).map { Services.Entry(9_000_000_000L + it, "Film $it", null, 2000 + it % 25) }
        val back = Services.decode(spec.name, Services.encode(Services.Fetched(spec.name, entries.size, entries)), Services.readCap(spec))!!
        assertEquals(1_200, back.entries.size)
        assertTrue(Services.readCap(spec) > Services.maxEntries(Services.Mode.ORIGINALS))
    }

    /** final-1.16.1 M5: a provider TMDB id in any TMDB list stopped the Wikipedia title match from running. */
    @Test fun aProviderTmdbIdDoesNotMaskWikipediaLists() {
        val tmdbAll = Services.ListSpec("netflix", false, Services.Mode.ON_NOW, "8", "US") to Services.Fetched("a", 1, listOf(Services.Entry(42, "Copper Lanes", null, 2021)))
        val wiki = WikiOriginals.spec("netflix") to Services.Fetched("w", 1, listOf(Services.Entry(9_000_000_007L, "Copper Lanes", null, 2021)))
        val r = Services.match(listOf(tmdbAll, wiki), listOf(Services.Item("m:1", false, "Copper Lanes", 2021)), mapOf("m:1" to 42L))
        assertEquals(setOf("m:1"), r.keys("netflix", Services.Mode.ON_NOW))
        assertEquals(setOf("m:1"), r.keys("netflix", Services.Mode.ORIGINALS)) // Made by Netflix, from Wikipedia
        // A wrong year still doesn't match by title.
        val r2 = Services.match(listOf(tmdbAll, wiki), listOf(Services.Item("m:1", false, "Copper Lanes", 1990)), mapOf("m:1" to 42L))
        assertTrue(r2.keys("netflix", Services.Mode.ORIGINALS).isEmpty())
    }
}
