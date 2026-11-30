package me.proctor.shieldplayer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Fake wikitext shaped like Wikipedia's "List of ... original films" pages. Made-up titles only. */
class WikiOriginalsTest {
    private val yearlyPage = """
Intro text with a stray year 1999 that is not in a table.
==Feature films==
{| class="wikitable sortable" style="width:100%"
! style="width:35%;"| Title !! Premiere !! Genre !! Runtime
|-
| ''[[Copper Lanes]]''
| January 5, 2022
| Drama
| {{sort|90|1 h 30 min}}
|-
| ''[[Harbor Lights (2022 film)|Harbor Lights]]''<ref>{{cite web |title=Fake source 2031 |url=https://example.invalid}}</ref>
| {{dts|2022|03|18}}
| Thriller
| 101 min
|-
| ''{{sort|Quiet Orchard, The|[[The Quiet Orchard]]}}''{{efn|Originally titled ''Orchard''.}}
| May 1, 2022 <ref name="x" />
| Comedy || 95 min
|-
| ''Unlinked Title''[a]
| June 2, 2022
|}
==Documentaries==
{| class="wikitable"
! Title
! Release date
|-
| ''[[Salt & Stone]]''
| 2022
|}
""".trimIndent()

    @Test fun parsesTitlesAndYearsFromATable() {
        val films = WikiOriginals.parseFilms(yearlyPage, "List of Netflix original films (2022)")
        assertEquals(listOf("Copper Lanes", "Harbor Lights", "The Quiet Orchard", "Unlinked Title", "Salt & Stone"), films.map { it.title })
        assertTrue(films.all { it.year == 2022 })
    }

    @Test fun multiYearTableWithRowspansAndHeadings() {
        val page = """
=== 2019 ===
{| class="wikitable"
! Year !! Title !! Director
|-
| rowspan="2" | 2019 || ''[[Paper Kings]]'' || {{sortname|Ada|Lovell}}
|-
| ''[[Ember Coast]]'' || {{sortname|Ben|Ortiz|Ben Ortiz (director)}}
|-
| 2021 || ''[[Lanternfall]]'' || Someone
|}
=== 2024 ===
{| class="wikitable"
! Title !! Notes
|-
| ''[[Saltmarsh]]'' || remake of a 1987 film
|}
""".trimIndent()
        val films = WikiOriginals.parseFilms(page, "List of Example original films")
        assertEquals(listOf(WikiOriginals.Film("Paper Kings", 2019), WikiOriginals.Film("Ember Coast", 2019), WikiOriginals.Film("Lanternfall", 2021),
            WikiOriginals.Film("Saltmarsh", 1987)), films)
        // (Saltmarsh's only year in its row is in Notes: the row wins over the heading. Known limit, documented.)
    }

    @Test fun headingYearWhenTheRowHasNone() {
        val films = WikiOriginals.parseFilms("== 2023 ==\n{| class=\"wikitable\"\n! Title !! Genre\n|-\n| ''[[Night Ferry]]'' || Drama\n|}", "")
        assertEquals(listOf(WikiOriginals.Film("Night Ferry", 2023)), films)
    }

    @Test fun cleansFootnotesSortAndSortname() {
        assertEquals("The Quiet Orchard", WikiOriginals.clean("''{{sort|Quiet Orchard, The|[[The Quiet Orchard]]}}''<ref name=\"a\"/>"))
        assertEquals("Ada Lovell", WikiOriginals.clean("{{sortname|Ada|Lovell}}"))
        assertEquals("Ben Ortiz", WikiOriginals.clean("{{sortname|Ben|Ortiz|Ben Ortiz (director)}}"))
        assertEquals("Harbor Lights", WikiOriginals.clean("''[[Harbor Lights (2022 film)|Harbor Lights]]''<ref>Some {{cite web|title=x}} cite</ref>"))
        assertEquals("Copper Lanes", WikiOriginals.clean("''[[Copper Lanes]]''[1]{{efn|note}}†"))
        assertEquals("Salt & Stone", WikiOriginals.clean("''Salt &amp; Stone''<!-- c -->"))
        assertEquals("Two Lines", WikiOriginals.clean("Two<br />Lines"))
    }

    @Test fun ignoresNonTablesAndBoundsRows() {
        assertEquals(emptyList<WikiOriginals.Film>(), WikiOriginals.parseFilms("Just prose about ''Some Film'' (2020).", ""))
        val big = "{| class=\"wikitable\"\n! Title !! Year\n" + (1..5_000).joinToString("") { "|-\n| ''[[Film $it]]'' || 2020\n" } + "|}"
        val films = WikiOriginals.parseFilms(big, "")
        assertEquals(WikiOriginals.MAX_ROWS_PER_PAGE, films.size)
        val long = "{| class=\"wikitable\"\n! Title !! Year\n|-\n| ''" + "x".repeat(400) + "'' || 2020\n|}"
        assertEquals(emptyList<WikiOriginals.Film>(), WikiOriginals.parseFilms(long, ""))
    }

    @Test fun apiAnswers() {
        assertEquals("== a ==", WikiOriginals.wikitextOf("""{"parse":{"title":"X","pageid":1,"wikitext":"== a =="}}"""))
        assertEquals("b", WikiOriginals.wikitextOf("""{"parse":{"title":"X","wikitext":{"*":"b"}}}"""))
        assertNull(WikiOriginals.wikitextOf("""{"error":{"code":"missingtitle"}}"""))
        assertNull(WikiOriginals.wikitextOf("<html>"))
        val pfx = """{"query":{"prefixsearch":[{"ns":0,"title":"List of Netflix original films (2022)"},{"ns":0,"title":"List of Netflix original films (since 2026)"},
            {"ns":0,"title":"List of Netflix original films"},{"ns":0,"title":"List of Netflix original films (2022) extra"},{"ns":0,"title":"List of Netflix original films (2015–2017)"}]}}"""
        assertEquals(listOf("List of Netflix original films (2022)", "List of Netflix original films (since 2026)", "List of Netflix original films",
            "List of Netflix original films (2015–2017)"), WikiOriginals.parsePrefix(pfx, "List of Netflix original films"))
    }

    @Test fun urlsAreHttpsMediaWikiApiOnly() {
        val u = WikiOriginals.parseUrl("List of Disney+ original films")
        assertTrue(u.startsWith("https://en.wikipedia.org/w/api.php?action=parse&"))
        assertTrue("page=List+of+Disney%2B+original+films" in u && "prop=wikitext" in u)
        assertTrue(WikiOriginals.prefixUrl("List of Netflix original films").startsWith("https://en.wikipedia.org/w/api.php?action=query&"))
        assertTrue(WikiOriginals.SOURCES.map { it.service }.containsAll(Services.ALL.map { it.id }))
        assertTrue(WikiOriginals.USER_AGENT.startsWith("CatsEye/"))
    }

    @Test fun unionsWithTmdbForMadeBy() {
        val wiki = WikiOriginals.entries(WikiOriginals.parseFilms(yearlyPage, "List of Netflix original films (2022)"))
        val lists = listOf(
            WikiOriginals.spec("netflix") to Services.Fetched("w", wiki.size, wiki),
            Services.ListSpec("netflix", false, Services.Mode.ORIGINALS, "178464", null) to Services.Fetched("t", 1, listOf(Services.Entry(9, "Tmdb Only Film", null, 2021))),
        )
        val items = listOf(Services.Item("m:1", false, "Copper Lanes", 2022), Services.Item("m:2", false, "Tmdb Only Film", 2021),
            Services.Item("m:3", false, "Copper Lanes", 1994), Services.Item("m:4", false, "The Quiet Orchard (2022)".let { Vod.cleanTitle(it) }, 2022))
        assertEquals(setOf("m:1", "m:2", "m:4"), Services.match(lists, items).keys("netflix", Services.Mode.ORIGINALS))
        assertEquals(WikiOriginals.entries(listOf(WikiOriginals.Film("A", 2020))), WikiOriginals.entries(listOf(WikiOriginals.Film("A", 2020)))) // stable ids
    }
}
