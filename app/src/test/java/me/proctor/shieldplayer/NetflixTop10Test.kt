package me.proctor.shieldplayer

import me.proctor.shieldplayer.ui.TOP10_ROW
import me.proctor.shieldplayer.ui.withServiceRows
import me.proctor.shieldplayer.ui.withTop10Row
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.IOException

/** A fake Top 10 TSV in Netflix's country-file shape. Made-up titles only. */
class NetflixTop10Test {
    private val head = "country_name\tcountry_iso2\tweek\tcategory\tweekly_rank\tshow_title\tseason_title\tcumulative_weeks_in_top_10"
    private fun row(iso: String, week: String, cat: String, rank: Int, show: String, season: String = "N/A") =
        "Country $iso\t$iso\t$week\t$cat\t$rank\t$show\t$season\t1"

    private val fixture = listOf(
        head,
        row("CA", "2026-11-22", "Films", 1, "Not Ours"),
        row("US", "2026-11-22", "Films", 1, "Copper Lanes"),
        row("US", "2026-11-22", "Films", 2, "Harbor Lights"),
        row("US", "2026-11-22", "TV", 1, "Saltmarsh", "Saltmarsh: Season 3"),
        row("US", "2026-11-22", "TV", 2, "Paper Kings: Limited Series", "Paper Kings: Limited Series"),
        row("US", "2026-11-22", "TV", 3, "Nowhere In Library", "Nowhere In Library: Season 1"),
        row("US", "2026-11-15", "Films", 1, "Old Week Film"),
        "garbage line",
        row("US", "2026-11-22", "Films", 11, "Rank Out Of Range"),
        row("US", "not-a-date", "Films", 3, "Bad Week"),
        row("US", "2026-11-22", "Podcasts", 1, "Bad Category"),
        "Country US\tUS\t2026-11-22\tFilms\t4\t" + "x".repeat(3_000) + "\tN/A\t1",
    )

    @Test fun parsesOnlyTheNewestUsWeek() {
        val w = NetflixTop10.parse(fixture.asSequence(), "US")!!
        assertEquals("2026-11-22", w.week)
        assertEquals(listOf("Saltmarsh", "Copper Lanes", "Paper Kings", "Harbor Lights", "Nowhere In Library"), w.entries.map { it.title })
        assertEquals(listOf(1, 1, 2, 2, 3), w.entries.map { it.rank })
    }

    @Test fun newerWeekLaterInTheFileReplacesTheOlderOne() {
        val w = NetflixTop10.parse(sequenceOf(head, row("US", "2026-11-08", "Films", 1, "A"), row("US", "2026-11-15", "Films", 1, "B")), "US")!!
        assertEquals("2026-11-15", w.week); assertEquals(listOf("B"), w.entries.map { it.title })
    }

    @Test fun refusesAWrongHeaderOrEmptyFile() {
        assertNull(NetflixTop10.parse(emptySequence()))
        assertNull(NetflixTop10.parse(sequenceOf("a\tb\tc", row("US", "2026-11-22", "Films", 1, "X"))))
        assertNull(NetflixTop10.parse(sequenceOf(head, row("CA", "2026-11-22", "Films", 1, "X")), "US"))
        // Header columns found by name, in any order, with a byte order mark.
        val swapped = "﻿week\tcountry_iso2\tcategory\tweekly_rank\tshow_title"
        assertEquals("Y", NetflixTop10.parse(sequenceOf(swapped, "2026-11-22\tUS\tTV\t1\tY: Season 2"), "US")!!.entries.single().title)
    }

    @Test fun keepsAtMostTenPerCategory() {
        val lines = listOf(head) + (1..10).flatMap { r -> listOf(row("US", "2026-11-22", "Films", r, "F$r"), row("US", "2026-11-22", "Films", r, "Dup$r"), row("US", "2026-11-22", "TV", r, "T$r")) }
        val w = NetflixTop10.parse(lines.asSequence())!!
        assertEquals(20, w.entries.size)
        assertTrue(w.entries.none { it.title.startsWith("Dup") })
    }

    @Test fun stripsSeasonSuffixes() {
        assertEquals("Saltmarsh", NetflixTop10.showName("Saltmarsh: Season 3"))
        assertEquals("Paper Kings", NetflixTop10.showName("Paper Kings: Limited Series"))
        assertEquals("Paper Kings", NetflixTop10.showName("Paper Kings (Limited Series)"))
        assertEquals("Ember Coast", NetflixTop10.showName("Ember Coast: Part 2"))
        assertEquals("Ember Coast", NetflixTop10.showName("Ember Coast: Volume 1"))
        assertEquals("Ember Coast", NetflixTop10.showName("Ember Coast - Season 4"))
        assertEquals("Ember Coast", NetflixTop10.showName("Ember Coast: The Final Season"))
        // Near-misses keep their names.
        assertEquals("Seasons of Ash", NetflixTop10.showName("Seasons of Ash"))
        assertEquals("Ember Coast: Origins", NetflixTop10.showName("Ember Coast: Origins"))
    }

    private fun movie(id: String, name: String) = Movie(id, name, null, null, "c", 0, "mp4")
    private fun show(id: String, name: String) = Show(id, name, null, null, null, null, null, "c", 0)

    @Test fun matchesLibraryTitlesWithTheSharedNormalizer() {
        val w = NetflixTop10.parse(fixture.asSequence())!!
        val movies = listOf(movie("1", "EN - Copper Lanes (2026)"), movie("2", "Harbor Lights (1987)"), movie("3", "Harbor Lights (2026)"))
        val shows = listOf(show("9", "Saltmarsh"), show("8", "Paper Kings (2024)"))
        val m = NetflixTop10.match(w, movies, shows)
        assertEquals(listOf("s:9", "m:1", "s:8", "m:3"), m.map { it.first.key }) // the remake: newest wins
        // Living room review #19: one row, numbered in order (it read 1, 1, 2, 2), at most ten.
        assertEquals(listOf(1, 2, 3, 4), m.map { it.second })
    }

    @Test fun fewerThanThreeMatchesHidesTheRow() {
        val w = NetflixTop10.parse(fixture.asSequence())!!
        assertEquals(emptyList<Pair<Tile, Int>>(), NetflixTop10.match(w, listOf(movie("1", "Copper Lanes")), listOf(show("9", "Saltmarsh"))))
        assertEquals(emptyList<Pair<Tile, Int>>(), NetflixTop10.match(null, emptyList(), emptyList()))
        val rows = listOf(BrowseRow(AppState.CONTINUE, "Continue", listOf(Tile.Film(movie("5", "Z"))), RowStyle.POSTER), BrowseRow("b", "B", emptyList(), RowStyle.POSTER))
        assertEquals(rows, withTop10Row(rows, listOf(Tile.Film(movie("1", "A")) to 1, Tile.Film(movie("2", "B")) to 2)))
        val three = (1..3).map { Tile.Film(movie("$it", "M$it")) to it }
        assertEquals(listOf(AppState.CONTINUE, TOP10_ROW, "b"), withTop10Row(rows, three).map { it.id })
    }

    @Test fun cachedWeekRoundTripsAndIsBounded() {
        val w = NetflixTop10.Week("2026-11-22", listOf(NetflixTop10.Entry(true, 1, "Saltmarsh"), NetflixTop10.Entry(false, 2, "Copper\tLanes")))
        val back = ServiceSync.decodeTop10(ServiceSync.encodeTop10(w))!!
        assertEquals("2026-11-22", back.week); assertEquals(listOf("Saltmarsh", "Copper Lanes"), back.entries.map { it.title })
        assertNull(ServiceSync.decodeTop10("nope"))
        val big = "v1\tw\n" + (1..500).joinToString("\n") { "m\t1\tT$it" }
        assertEquals(20, ServiceSync.decodeTop10(big)!!.entries.size)
    }

    @Test fun downloadStopsAtTheSizeCapAndTheDeadline() {
        val s = CappedStream(ByteArrayInputStream(ByteArray(10_000)), cap = 4_096, deadline = Long.MAX_VALUE)
        val buf = ByteArray(1_024)
        val e = runCatching { while (s.read(buf, 0, buf.size) >= 0) {} }.exceptionOrNull()
        assertTrue(e is IOException); assertTrue(s.read <= 4_096 + 1_024)
        var now = 0L
        val late = CappedStream(ByteArrayInputStream(ByteArray(100)), cap = 1_000, deadline = 10, clock = { now })
        late.read(); now = 11
        assertTrue(runCatching { late.read() }.exceptionOrNull() is IOException)
        assertTrue(Top10Fetch.URL_.startsWith("https://www.netflix.com/"))
        assertTrue(Top10Fetch.CAP in 50L * 1024 * 1024..64L * 1024 * 1024)
    }

    @Test fun streamsAMultiCountryFileKeepingOnlyTheUsWeek() {
        // Netflix's order: countries A to Z, newest week first. Thousands of other rows stream past.
        val sb = StringBuilder(head).append('\n')
        for (c in listOf("AR", "BR", "CA", "DE", "GB", "US", "ZA")) for (wk in listOf("2026-11-22", "2026-11-15", "2026-11-08")) for (cat in listOf("Films", "TV")) for (r in 1..10)
            sb.append(row(c, wk, cat, r, "$c $wk $cat $r" + if (cat == "TV") ": Season 2" else "")).append('\n')
        val bytes = sb.toString().toByteArray()
        val stream = CappedStream(ByteArrayInputStream(bytes), cap = bytes.size.toLong() + 1, deadline = Long.MAX_VALUE)
        val w = stream.bufferedReader().use { NetflixTop10.parse(it.lineSequence(), "US") }!!
        assertEquals("2026-11-22", w.week)
        assertEquals(20, w.entries.size)
        assertTrue(w.entries.all { it.title.startsWith("US 2026-11-22") })
        assertTrue(w.entries.filter { it.tv }.all { !it.title.contains("Season") })
        assertEquals(bytes.size.toLong(), stream.read)
        // The same file past the cap stops with an error instead of a partial week.
        val small = CappedStream(ByteArrayInputStream(bytes), cap = bytes.size / 2L, deadline = Long.MAX_VALUE)
        assertTrue(runCatching { small.bufferedReader().use { NetflixTop10.parse(it.lineSequence(), "US") } }.exceptionOrNull() is IOException)
        // Not idle any more (a player started): the download stops.
        val stopped = CappedStream(ByteArrayInputStream(bytes), cap = Long.MAX_VALUE, deadline = Long.MAX_VALUE, stop = { true })
        assertTrue(runCatching { stopped.bufferedReader().use { NetflixTop10.parse(it.lineSequence(), "US") } }.exceptionOrNull() is IOException)
    }

    @Test fun redirectsOnlyWithinWwwNetflixCom() {
        val from = Top10Fetch.URL_
        assertEquals("https://www.netflix.com/tudum/top10/data/x.tsv", Top10Fetch.redirectTarget(from, "/tudum/top10/data/x.tsv").toString())
        assertEquals("https://www.netflix.com/a.tsv", Top10Fetch.redirectTarget(from, "https://www.netflix.com/a.tsv").toString())
        assertEquals("https://www.netflix.com:443/a", Top10Fetch.redirectTarget(from, "https://www.netflix.com:443/a").toString())
        listOf("http://www.netflix.com/a", "https://top10.netflix.com/a", "https://evil.example/a", "https://www.netflix.com.evil.example/a",
            "https://user@www.netflix.com/a", "https://www.netflix.com:8443/a", "//evil.example/a", "ftp://www.netflix.com/a", "", null,
            "https://www.netflix.com/" + "a".repeat(3_000)).forEach { assertNull(it ?: "null", Top10Fetch.redirectTarget(from, it)) }
    }

    /** 1.20: the service chips became one row per service with matches, placed after the first three rows. */
    @Test fun serviceRowsOnlyForServicesWithTitles() {
        val lists = listOf(
            Services.ListSpec("netflix", false, Services.Mode.ORIGINALS, "1", null) to Services.Fetched("a", 1, listOf(Services.Entry(1, "Copper Lanes", null, 2019))),
            Services.ListSpec("hulu", false, Services.Mode.ON_NOW, "15", "US") to Services.Fetched("b", 1, listOf(Services.Entry(2, "Harbor Lights", null, 2022), Services.Entry(3, "Other", null, 2020))),
        )
        val m1 = movie("1", "Copper Lanes (2019)"); val m2 = movie("2", "Harbor Lights (2022)"); val m3 = movie("3", "Other (2020)"); val m4 = movie("4", "Alone (2021)")
        val r = Services.match(lists, listOf(m1, m2, m3, m4).map { Services.Item("m:${it.id}", false, it.title, it.year) })
        val rows = listOf(
            BrowseRow("continue", "Continue Watching", listOf(Tile.Film(m2)), RowStyle.POSTER),
            BrowseRow("vcat:1", "Drama", listOf(Tile.Film(m1), Tile.Film(m3)), RowStyle.POSTER, rowKey = "k"),
            BrowseRow("vcat:2", "Comedy", listOf(Tile.Film(m2), Tile.Film(m4)), RowStyle.POSTER),
            BrowseRow("vcat:3", "Thriller", listOf(Tile.Film(m4)), RowStyle.POSTER))
        val out = withServiceRows(rows, r, tv = false)
        // Hulu has two titles, Netflix one: most first, after the first three rows; Disney (no titles) has no row.
        assertEquals(listOf("continue", "vcat:1", "vcat:2", "svc:hulu", "svc:netflix", "vcat:3"), out.map { it.id })
        assertEquals("On Netflix", out[4].title)
        assertEquals(listOf("m:1"), out[4].tiles.map { it.key }); assertNull(out[4].rowKey)
        assertEquals(listOf("m:2", "m:3"), out[3].tiles.map { it.key }) // each title once, in row order
        assertEquals(rows, withServiceRows(rows, r, tv = true)) // no shows matched
        assertEquals(rows, withServiceRows(rows, null, tv = false)) // lists not loaded yet
        // Fewer rows than the place: at the end; only titles in these rows count (Netflix's one isn't in Continue Watching).
        assertEquals(listOf("continue", "svc:hulu"), withServiceRows(rows.take(1), r, tv = false).map { it.id })
    }

    /** Review 1.20 B B2: while a new build runs, the last service rows stay, keeping only titles still in the rows. */
    @Test fun lastServiceRowsStaySplicedIn() {
        val m1 = movie("1", "A (2019)"); val m2 = movie("2", "B (2020)"); val m3 = movie("3", "C (2021)")
        val rows = listOf(
            BrowseRow("continue", "Continue Watching", listOf(Tile.Film(m1)), RowStyle.POSTER),
            BrowseRow("vcat:1", "Drama", listOf(Tile.Film(m1), Tile.Film(m3)), RowStyle.POSTER),
            BrowseRow("vcat:2", "Comedy", listOf(Tile.Film(m3)), RowStyle.POSTER),
            BrowseRow("vcat:3", "Thriller", listOf(Tile.Film(m3)), RowStyle.POSTER))
        val last = listOf(
            BrowseRow("svc:netflix", "On Netflix", listOf(Tile.Film(m1), Tile.Film(m2)), RowStyle.POSTER), // m2 has left the library
            BrowseRow("svc:hulu", "On Hulu", listOf(Tile.Film(m2)), RowStyle.POSTER)) // nothing left: dropped
        val out = me.proctor.shieldplayer.ui.spliceServiceRows(rows, last)
        assertEquals(listOf("continue", "vcat:1", "vcat:2", "svc:netflix", "vcat:3"), out.map { it.id })
        assertEquals(listOf("m:1"), out[3].tiles.map { it.key })
        assertEquals(rows, me.proctor.shieldplayer.ui.spliceServiceRows(rows, emptyList()))
    }

    /** final-1.16.1 M6: with no year in the file, an old film of the same name showed as this week's #2. */
    @Test fun filmsMatchOnlyAroundTheChartYear() {
        val w = NetflixTop10.parse(fixture.asSequence())!!
        val m = NetflixTop10.match(w, listOf(movie("1", "Copper Lanes (2026)"), movie("2", "Harbor Lights (1987)")), listOf(show("9", "Saltmarsh"), show("8", "Paper Kings")))
        assertEquals(listOf("s:9", "m:1", "s:8"), m.map { it.first.key }) // 1987's Harbor Lights is left out
    }

    /** final-1.16.1 H1: the Top 10 row matched the whole library, adult and hidden sections included. */
    @Test fun top10NeverShowsAdultOrHiddenTitles() {
        val w = NetflixTop10.parse(fixture.asSequence())!!
        val cats = listOf(Category("ok", "Movies"), Category("x", "XXX Adults"), Category("hid", "FR | Cinema"))
        val films = listOf(Movie("1", "Copper Lanes (2026)", null, null, "x", 0, "mp4"), Movie("3", "Harbor Lights (2026)", null, null, "hid", 0, "mp4"))
        val shows = listOf(show("9", "Saltmarsh"), show("8", "Paper Kings"))
        val visible = Catalog.visibleVod(cats, films, showAdult = false, hides = { it == "FR | Cinema" }) { it.categoryId }
        assertTrue(visible.isEmpty())
        val rows = withTop10Row(listOf(BrowseRow("home:x", "X", emptyList(), RowStyle.POSTER)), NetflixTop10.match(w, visible, shows))
        assertTrue(rows.none { r -> r.tiles.any { it.key == "m:1" || it.key == "m:3" } })
        // The whole library (what 1.16.1 matched against) would have put both on Home.
        assertEquals(setOf("m:1", "m:3"), NetflixTop10.match(w, films, shows).map { it.first.key }.filter { it.startsWith("m:") }.toSet())
        // With the PIN's adult switch on, the adult film may show; the hidden section still never does.
        assertEquals(listOf("1"), Catalog.visibleVod(cats, films, showAdult = true, hides = { it == "FR | Cinema" }) { it.categoryId }.map { it.id })
    }
}
