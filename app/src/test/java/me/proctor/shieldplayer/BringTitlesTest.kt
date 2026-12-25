package me.proctor.shieldplayer

import me.proctor.shieldplayer.sync.CatalogView
import me.proctor.shieldplayer.sync.NewEpisodes
import me.proctor.shieldplayer.sync.ProfileLibrary
import me.proctor.shieldplayer.sync.Profiles
import me.proctor.shieldplayer.sync.RecordStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 1.46: movies and shows in Bring your favorites. Every title here is made up. */
class BringTitlesTest {
    private var n = 0
    private fun mv(name: String, tmdb: String? = null) = Movie("${++n}", name, null, null, "c", 0, "mp4", tmdb)
    private fun sh(name: String, tmdb: String? = null) = Show("${++n}", name, null, null, null, null, null, "c", 0, tmdb)
    private val movies = listOf(mv("Copper Valley (1992)"), mv("Copper Valley (2026)"), mv("Tidebreak (2016)"), mv("Tidebreak 2 (2024)"), mv("12 Marlow Street (2016)"), mv("The Lantern Keeper (2021)"),
        mv("Rook & Raven (2019)"), mv("4K - Paper Moons (2020)", "77"), mv("Paper Moons (2020)"), mv("US | Paper Moons [HD] (2020)", "77"), mv("Nightjar (2018)"), mv("1944 (2017)"), mv("(400) Nights of Rain (2009)"),
        mv("Salt, Smoke, Iron (2011)"), mv("The Long Road: A Very Great Journey Home (2003)"), mv("IT: Below the Hill (2019)"), mv("Quiet Harbor"), mv("Quiet Harbor (2015)"), mv("Wait for It... (2010)"),
        mv("Sable's Crossing (2014)"), mv("FR - Petit Lac (2012)"), mv("Runner Station 2049 (2017)"), mv("Starfall: Episode II (2002)"))
    private val shows = listOf(sh("Nightjar (2018)"), sh("Harbor Unit (2015)"), sh("Harbor Unit: Night Shift (2020)"), sh("The Desk (2005)"), sh("Desk (2001)"))
    private val m = TitleMatcher(movies.map { it to "MOVIES" }, shows.map { it to "SERIES" })

    private fun found(typed: String) = m.match(typed).found?.let { "${it.name}, ${it.section}" }
    private fun asks(typed: String, vararg names: String) { val x = m.match(typed); assertNull("$typed isn't ticked: ${x.found}", x.found); assertEquals(typed, names.toList(), x.options.map { "${it.name}, ${it.section}" }) }

    @Test fun titleAndYear() {
        assertEquals("Copper Valley (2026), Movie", found("Copper Valley (2026)"))
        assertEquals("Tidebreak 2 (2024), Movie", found("tidebreak 2 (2024)")); assertEquals("Tidebreak (2016), Movie", found("Tidebreak"))
        assertEquals("12 Marlow Street (2016), Movie", found("12 Marlow Street (2016)")); assertEquals("12 Marlow Street (2016), Movie", found("12 MARLOW STREET 2016"))
        assertEquals("1944 (2017), Movie", found("1944")); assertEquals("a year in the title is the title", "Runner Station 2049 (2017), Movie", found("Runner Station 2049"))
        // Punctuation, "&" and "and", apostrophes, tags of either app.
        assertEquals("Rook & Raven (2019), Movie", found("rook and raven")); assertEquals("Rook & Raven (2019), Movie", found("Rook  &  Raven [2019]"))
        assertEquals("Sable's Crossing (2014), Movie", found("Sables Crossing")); assertEquals("IT: Below the Hill (2019), Movie", found("It Below the Hill"))
        assertEquals("Paper Moons (2020), Movie", found("Paper Moons (4K)")?.replace("4K - ", "")?.replace("US | ", "")?.replace(" [HD]", ""))
        assertEquals("(400) Nights of Rain (2009), Movie", found("(400) Nights of Rain"))
        assertEquals("Harbor Unit (2015), Show", found("Harbor Unit"))
    }

    /** Anything that can mean two things, or isn't quite it, is a question. */
    @Test fun neverAGuess() {
        asks("Copper Valley", "Copper Valley (2026), Movie", "Copper Valley (1992), Movie")
        asks("Nightjar", "Nightjar (2018), Movie", "Nightjar (2018), Show"); asks("Nightjar (2018)", "Nightjar (2018), Movie", "Nightjar (2018), Show")
        asks("Copper Valley (2010)", "Copper Valley (2026), Movie", "Copper Valley (1992), Movie")
        asks("Tidebreak (2017)", "Tidebreak (2016), Movie")
        asks("Quiet Harbor", "Quiet Harbor (2015), Movie", "Quiet Harbor, Movie"); assertEquals("Quiet Harbor (2015), Movie", found("Quiet Harbor (2015)"))
        // "The" may make it another title, unless the year agrees.
        asks("Lantern Keeper", "The Lantern Keeper (2021), Movie"); assertEquals("The Lantern Keeper (2021), Movie", found("Lantern Keeper (2021)"))
        assertEquals("The Desk (2005), Show", found("The Desk")); assertEquals("Desk (2001), Show", found("Desk"))
        // Another country's only: asked.
        asks("Petit Lac", "FR - Petit Lac (2012), Movie")
        // Spelled nearly so.
        asks("Tidebreek 2", "Tidebreak 2 (2024), Movie")
        assertEquals(BringMatch(null), m.match("Zebra Orchard (2024)")); assertEquals(BringMatch(null), m.match("The")); assertEquals(BringMatch(null), m.match("???"))
        // Two ids for one name and year: which section says which.
        val two = TitleMatcher(listOf(mv("Pale Fox (2011)", "5") to "DRAMA", mv("Pale Fox (2011)", "6") to "KIDS"), emptyList()).match("pale fox")
        assertEquals(listOf("Movie \u00B7 DRAMA", "Movie \u00B7 KIDS"), two.options.map { it.section })
    }

    /** A country typed has to be the title's own: "(UK)" never ticks the American one, or one that names none. */
    @Test fun aCountryTypedHasToAgree() {
        val x = TitleMatcher(listOf(mv("Salt Road (2012)"), mv("US | Pine Hollow (2018)")).map { it to "MOVIES" }, listOf(sh("Bureau Nine (UK) (2001)"), sh("Bureau Nine (US) (2005)"), sh("Night Ferry (US) (2010)"), sh("Glass Pier (UK)"), sh("Glass Pier (US)")).map { it to "SERIES" })
        fun f(t: String) = x.match(t).found?.name
        fun q(t: String, vararg n: String) { val r = x.match(t); assertNull("$t isn't ticked: ${r.found}", r.found); assertEquals(t, n.toList(), r.options.map { it.name }) }
        for (t in listOf("Bureau Nine (UK)", "bureau nine (gb)", "UK: Bureau Nine", "Bureau Nine (UK) (2001)", "Bureau Nine UK")) assertEquals(t, "Bureau Nine (UK) (2001)", f(t))
        for (t in listOf("Bureau Nine (US)", "Bureau Nine (USA) (2005)", "Bureau Nine (2005)")) assertEquals(t, "Bureau Nine (US) (2005)", f(t))
        q("Night Ferry (UK)", "Night Ferry (US) (2010)"); q("Night Ferry (UK) (2010)", "Night Ferry (US) (2010)"); q("Night Ferry (UK) 2010", "Night Ferry (US) (2010)"); assertNull(x.match("Night Fer... (UK) (2010)").found)
        q("Salt Road (UK)", "Salt Road (2012)"); q("Salt Road (UK) (2012)", "Salt Road (2012)"); q("Bureau Nine (UK) (2005)", "Bureau Nine (US) (2005)")
        q("Bureau Nine (CA)", "Bureau Nine (US) (2005)", "Bureau Nine (UK) (2001)")
        assertEquals("the other app's own tag", "US | Pine Hollow (2018)", f("US | Pine Hollow")); assertEquals("none typed: as before", "Night Ferry (US) (2010)", f("Night Ferry"))
        assertEquals("no years to tell them apart", listOf("Glass Pier (US)", "Glass Pier (UK)"), x.match("Glass Pier").options.map { it.name }); assertEquals("Glass Pier (UK)", f("Glass Pier (UK)"))
    }

    @Test fun titlesCutShort() {
        asks("The Long Road: A Very Gre...", "The Long Road: A Very Great Journey Home (2003), Movie")
        assertEquals("the year settles it", "The Long Road: A Very Great Journey Home (2003), Movie", found("The Long Road: A Very Gre... (2003)"))
        asks("Harbor Un\u2026", "Harbor Unit (2015), Show", "Harbor Unit: Night Shift (2020), Show")
        asks("Harbor Unit...", "Harbor Unit (2015), Show", "Harbor Unit: Night Shift (2020), Show")
        // Only episode II is here; the cut one could have been any of them.
        asks("Starfall: Episode I...", "Starfall: Episode II (2002), Movie")
        assertEquals("a title that really ends so", "Wait for It... (2010), Movie", found("Wait for It..."))
        assertEquals("only the year was cut", "Tidebreak 2 (2024), Movie", found("Tidebreak 2 (20..."))
        asks("Copper Valley (2...", "Copper Valley (2026), Movie", "Copper Valley (1992), Movie")
    }

    @Test fun readingAPastedList() {
        val r = BringTitles.read("My list:\n\n\u2022 Tidebreak 2 (2024)\n- Rook & Raven\n3. 1944\n1944\n(400) Nights of Rain\nSalt, Smoke, Iron\n***\n")
        assertEquals(listOf("My list:", "Tidebreak 2 (2024)", "Rook & Raven", "3. 1944", "1944", "(400) Nights of Rain", "Salt, Smoke, Iron"), r.names)
        assertEquals("a list number goes when the title has none", listOf("1944"), m.resolve("3. 1944").map { it.first })
        assertEquals(1, m.resolve("Salt, Smoke, Iron").size)
        val line = m.resolve("Tidebreak, 12 Marlow Street, Zebra Orchard, Rook & Raven")
        assertEquals("a list on one line", listOf("Tidebreak", "12 Marlow Street", "Zebra Orchard", "Rook & Raven"), line.map { it.first }); assertEquals(3, line.count { it.second.found != null })
        val many = BringTitles.read((1..400).joinToString("\n") { "Title $it" }); assertEquals(300, many.names.size); assertTrue(many.cut)
    }

    private val cat = CatalogView(emptyList(), movies, shows)
    private fun byName(s: String): Any = movies.firstOrNull { it.name == s } ?: shows.first { it.name == s }

    @Test fun savedInOrderAndUndone() {
        val store = RecordStore("tv1"); val lib = ProfileLibrary(store, Profiles(store).add("One").id, cat, "acct")
        lib.toggleMovie(movies[2]); Thread.sleep(400)
        val keys = lib.addTitles(listOf("Copper Valley (2026)", "Harbor Unit (2015)", "Tidebreak (2016)", "1944 (2017)", "The Desk (2005)").map(::byName))
        assertEquals("one was there already", 4, keys.size)
        assertEquals("the order given, ahead of what was there", listOf("Copper Valley", "1944", "Tidebreak"), lib.movies().map { it.title }); assertEquals(listOf("Harbor Unit", "The Desk"), lib.shows().map { it.title })
        val two = RecordStore("tv2").also { it.merge(store.all()) }
        assertEquals("another TV has the same", lib.movies(), ProfileLibrary(two, lib.profileId, cat, "acct").movies())
        lib.removeTitles(keys)
        assertEquals(listOf("Tidebreak"), lib.movies().map { it.title }); assertEquals(0, lib.shows().size)
        assertEquals("added again after an undo", 4, lib.addTitles(listOf("Copper Valley (2026)", "Harbor Unit (2015)", "1944 (2017)", "The Desk (2005)").map(::byName)).size); assertEquals(listOf("Copper Valley", "1944", "Tidebreak"), lib.movies().map { it.title })
    }

    /** "116 new": a long show with one episode watched, then added. Everything there today is where it starts. */
    @Test fun aShowJustAddedHasNothingNew() {
        val all = (1..9).flatMap { s -> (1..13).map { NewEpisodes.code(s, it) } }
        val s = shows[1]
        for (known in listOf(true, false)) for (seenOne in listOf(true, false)) for (byHand in listOf(true, false)) {
            val store = RecordStore("tv1"); val lib = ProfileLibrary(store, Profiles(store).add("One").id, cat, "acct")
            if (known) lib.saveLatest(s, all, 0)
            if (seenOne) lib.setWatched(s, listOf("s01e01"), true)
            if (byHand) lib.toggleShow(s) else lib.addTitles(listOf(s))
            lib.saveLatest(s, all, 0) // the next check
            assertEquals("known=$known watched one=$seenOne by hand=$byHand", 0, lib.newCodes(s).size)
            lib.saveLatest(s, all + "s10e01", 1)
            assertEquals("a later one is new", listOf("s10e01"), lib.newCodes(s)); assertEquals("what was watched stays", if (seenOne) setOf("s01e01") else emptySet<String>(), lib.watchedCodes(s))
        }
    }

    /** 300 lines against 8,000 movies and 2,700 shows. The bound is loose; the measured numbers are in spec.md "1.46". */
    @Test fun bigCatalogIsQuick() {
        val a = listOf("Amber", "Broken", "Crimson", "Distant", "Electric", "Fallen", "Golden", "Hollow", "Iron", "Jagged", "Kindred", "Lost", "Midnight", "Northern", "Open", "Pale", "Quiet", "Restless", "Silver", "Twisted")
        val b = listOf("Harbor", "Lantern", "Meadow", "Orchard", "Prairie", "Quarry", "River", "Station", "Tower", "Valley", "Window", "Yard", "Bridge", "Castle", "Desert", "Engine", "Forest", "Garden", "Hunter", "Island")
        val c = listOf("Rising", "Returns", "Forever", "Protocol", "Diaries", "Legacy", "Undone", "Begins", "Tonight", "Secrets")
        fun title(i: Int) = "${a[i % 20]} ${b[i / 20 % 20]}" + if (i >= 400) ": ${c[i / 400 % 10]}${if (i >= 4_000) " ${i / 4_000 + 1}" else ""}" else ""
        val mvs = (0 until 8_000).map { mv("${title(it)} (${1980 + it % 45})", if (it % 3 == 0) "$it" else null) to "MOVIES ${it % 30}" }
        val shs = (0 until 2_700).map { sh("${title(it * 3)} (${1990 + it % 35})") to "SERIES ${it % 12}" }
        val lines = (0 until 300).map { i -> val t = title(i * 26 % 8_000); when (i % 6) { 0 -> "$t (${1980 + i * 26 % 8_000 % 45})"; 1 -> t.uppercase(); 2 -> t.dropLast(3) + "..."; 3 -> t.replaceRange(2, 3, "x"); 4 -> "Zebra Umbrella $i"; else -> "${i}. $t" } }
        mvs.forEach { it.first.title; it.first.year }; shs.forEach { it.first.title; it.first.year } // the app's search has these already
        repeat(3) { round ->
            val t0 = System.nanoTime(); val x = TitleMatcher(mvs, shs); val t1 = System.nanoTime(); val r = lines.flatMap { x.resolve(it) }; val t2 = System.nanoTime()
            println("titles round $round: build ${(t1 - t0) / 1_000_000} ms, match ${(t2 - t1) / 1_000_000} ms, found ${r.count { it.second.found != null }}, ask ${r.count { it.second.options.isNotEmpty() }}, of ${r.size}")
            assertEquals(10_700, x.size); assertTrue("build and match under 8 s", (t2 - t0) / 1_000_000 < 8_000)
        }
        fun used() = Runtime.getRuntime().let { r -> repeat(3) { System.gc(); Thread.sleep(50) }; r.totalMemory() - r.freeMemory() }
        val before = used(); val held = TitleMatcher(mvs, shs); val mb = (used() - before) / 1_048_576.0
        println("titles memory: %.1f MB for %d".format(mb, held.size)); assertTrue("$mb MB", mb < 40)
        val same = TitleMatcher((0 until 8_000).map { mv("Harbor Night $it") to "A" }, emptyList())
        val t = System.nanoTime(); repeat(300) { same.resolve("Harbor Nigt..."); same.resolve("Harbor Night...") }; assertTrue((System.nanoTime() - t) / 1_000_000 < 15_000)
        assertFalse(same.match("Harbor Night...").found != null)
    }
}
