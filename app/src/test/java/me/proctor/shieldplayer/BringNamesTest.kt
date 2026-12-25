package me.proctor.shieldplayer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 1.45 Bring your favorites: reading a pasted list and matching it to the lineup. Every name and station here is made up or generic. */
class BringNamesTest {
    private var nextId = 1
    private fun ch(name: String, section: String = "US| ENTERTAINMENT") = Channel((nextId++).toString(), name, section, null) to section
    private fun lineup() = listOf(
        ch("US: ESPN HD", "US| SPORTS"), ch("US: ESPN 2 FHD", "US| SPORTS"), ch("US: ESPNU HD", "US| SPORTS"), ch("US: ESPN NEWS HD", "US| SPORTS"),
        ch("US: FOX SPORTS 1 HD", "US| SPORTS"), ch("US: FOX SPORTS 2 HD", "US| SPORTS"), ch("US: FOX NEWS CHANNEL HD", "US| NEWS"), ch("US: FOX BUSINESS HD", "US| NEWS"),
        ch("US: CNN HD", "US| NEWS"), ch("US: MSNBC HD", "US| NEWS"), ch("US: A&E HD"), ch("US: AMC HD"), ch("US: AMC+ HD"), ch("US: HGTV \u1D34\u1D30"), ch("US: FOOD NETWORK HD"),
        ch("US: HALLMARK CHANNEL HD"), ch("US: HALLMARK MYSTERY HD"), ch("US: HISTORY CHANNEL HD"), ch("US: NATIONAL GEOGRAPHIC HD"), ch("US: NAT GEO WILD HD"),
        ch("US: USA NETWORK HD"), ch("US: TNT HD"), ch("US: TLC HD"), ch("US: NICKELODEON HD"), ch("US: DISCOVERY CHANNEL HD"), ch("US: E! ENTERTAINMENT HD"), ch("US: BBC AMERICA HD"),
        ch("US: HBO EAST HD", "US| MOVIES"), ch("US: HBO WEST HD", "US| MOVIES"), ch("US: STARZ EAST HD", "US| MOVIES"), ch("US: MLB NETWORK HD", "US| SPORTS"), ch("US: MLB TV", "US| SPORTS"),
        ch("US: NBC DATELINE", "US| ENTERTAINMENT"), ch("ES: HBO HD", "ES| CINE"), ch("US: NBC HD", "US| LOCALS"), ch("US: NBC 4 SPRINGFIELD (KAAA)", "US| LOCALS"), ch("US: NBC 7 DENVER (KBBB)", "US| LOCALS"), ch("US: NBC 12 RIVERTON (WCCC)", "US| LOCALS"),
        ch("US: NBC SPORTS HD", "US| SPORTS"), ch("US: CBS HD", "US| ENTERTAINMENT"), ch("US: CBS SPORTS NETWORK HD", "US| SPORTS"),
        ch("US: ABC 9 DENVER (KDDD)", "US| LOCALS"), ch("US: ABC 5 SPRINGFIELD (WEEE)", "US| LOCALS"),
        ch("UK: SKY NEWS HD", "UK| NEWS"), ch("UK: ESPN HD", "UK| SPORTS"), ch("CA: TLC HD", "CA| ENTERTAINMENT"), ch("5 USA", "UK| ENTERTAINMENT"),
        ch("FR: CANAL+ CIN\u00C9MA", "FR| CINEMA"), ch("T\u00E9l\u00E9 Uno", "ES| GENERAL"),
    )
    private fun matcher(city: String? = "Denver") = BringMatcher(lineup(), "US", city)
    private fun id(name: String, section: String, epg: String?) = Channel((nextId++).toString(), name, section, null, epgId = epg) to section
    private fun asks(m: BringMatcher, typed: String, vararg want: String) {
        val r = m.match(typed); assertNull("$typed was ticked: ${r.found}", r.found)
        assertEquals(typed, want.toList(), r.options.map { "${it.name} / ${it.section}" })
    }

    // ---------------------------------------------------------------- independent review of 1.45: one wrong silent pick is worse than a question

    @Test fun sameNameIsNotTheSameStation() {
        asks(BringMatcher(listOf(id("US: NBC HD", "US| NEW YORK", "a.us"), id("US: NBC HD", "US| DENVER", "b.us"))), "NBC", "US: NBC HD / US| NEW YORK", "US: NBC HD / US| DENVER")
        asks(BringMatcher(listOf(id("US: FOX 5 HD", "US| ATLANTA", "c.us"), id("US: FOX 5 HD", "US| NEW YORK", "d.us"))), "Fox 5", "US: FOX 5 HD / US| ATLANTA", "US: FOX 5 HD / US| NEW YORK")
        asks(BringMatcher(listOf(id("US: FOX 5", "US| ATLANTA", null), id("US: FOX 5 RIVERTON", "US| LOCALS", null), id("US: FOX 6 RIVERTON", "US| LOCALS", null))), "FOX 5", "US: FOX 5 / US| ATLANTA", "US: FOX 5 RIVERTON / US| LOCALS")
        asks(BringMatcher(listOf(id("US: CITY NEWS", "US| A", null), id("US: CITY NEWS HD", "US| B", null))), "City News", "US: CITY NEWS / US| A", "US: CITY NEWS HD / US| B")
        // The network's name in the middle.
        asks(BringMatcher(listOf(id("US: NBC HD", "US| ENT", null), id("US: KBBB NBC 7 DENVER", "US| LOCALS", null), id("US: WCCC NBC 12 RIVERTON", "US| LOCALS", null)), "US", "Denver"), "NBC",
            "US: KBBB NBC 7 DENVER / US| LOCALS", "US: NBC HD / US| ENT", "US: WCCC NBC 12 RIVERTON / US| LOCALS")
        // One channel listed twice is one channel: the same guide id, or feeds the lists group together.
        assertEquals("US: TNT FHD", BringMatcher(listOf(id("US: TNT HD", "US| A", "TNT.us"), id("US: TNT FHD", "US| B", "tnt.us "))).name("tnt"))
        assertEquals("US: TNT FHD", BringMatcher(listOf(id("US: TNT HD", "US| A", null), id("US: TNT FHD", "US| A", "tnt.us"))).name("tnt"))
    }

    /** Lead's rule, 2026-12-24: one section and only this TV's country tag or quality words between them is one channel. */
    @Test fun ownCountryTagIsTheSameChannel() {
        fun eng(vararg n: String, home: String = "US") = BringMatcher(n.mapIndexed { i, x -> id(x, "ENGLISH", "g$i.us") }, home, "Denver")
        // The name as typed first, then the plain one, though the guide ids differ and wherever it's listed.
        assertEquals("AMC", eng("AMC (USA)", "AMC").name("amc")); assertEquals("AMC (USA)", eng("AMC", "AMC (USA)").name("AMC (USA)"))
        assertEquals("HISTORY", eng("HISTORY (USA)", "US: HISTORY FHD", "HISTORY").name("The History Channel"))
        assertEquals("NAT GEO WILD HD", eng("NAT GEO WILD (USA)", "NAT GEO WILD HD").name("Nat Geo Wild")); assertEquals("E!", eng("E!", "E! (USA)").name("E!"))
        assertEquals("a national channel of a broadcast network", "FOX NEWS", eng("FOX NEWS", "FOX NEWS (USA)").name("fox news"))
        // Never a broadcast network's own name.
        listOf("NBC", "CBS", "ABC", "FOX", "PBS", "CW", "ION", "FOX 5", "MY NETWORK TV").forEach { asks(eng(it, "$it (USA)"), it, "$it / ENGLISH", "$it (USA) / ENGLISH") }
        // East, West, plus-one, another word, country or section: still asked.
        asks(eng("HBO EAST", "HBO WEST (USA)"), "HBO", "HBO EAST / ENGLISH", "HBO WEST (USA) / ENGLISH")
        assertEquals("GEM", eng("GEM", "GEM +1 (USA)").name("Gem")); assertEquals("GEM 1 (USA)", eng("GEM +1", "GEM 1 (USA)").name("GEM 1")); assertEquals("GEM +1", eng("GEM +1", "GEM 1 (USA)").name("GEM+1"))
        asks(eng("ESPN2", "ESPN 2 (USA)"), "ESPN2", "ESPN2 / ENGLISH", "ESPN 2 (USA) / ENGLISH")
        asks(eng("NICK (UK)", "NICK (ES)"), "Nick", "NICK (UK) / ENGLISH", "NICK (ES) / ENGLISH")
        assertEquals("another country's isn't its twin", "AMC", eng("AMC (UK)", "AMC").name("AMC"))
        assertEquals("and there it's the other way round", "AMC", eng("AMC (UK)", "AMC", home = "GB").name("AMC"))
        asks(BringMatcher(listOf(id("AMC", "ENGLISH", "a.us"), id("AMC (USA)", "MOVIES", "b.us"))), "AMC", "AMC / ENGLISH", "AMC (USA) / MOVIES")
        asks(BringMatcher(listOf(id("AMC", "SPANISH", "a"), id("AMC (ES)", "SPANISH", "b"))), "AMC", "AMC / SPANISH", "AMC (ES) / SPANISH")
    }

    @Test fun plusOneIsAnotherChannel() {
        fun uk(vararg n: String) = BringMatcher(n.map { id(it, "UK| ENT", null) }, "GB")
        asks(uk("UK: ITV +1 HD"), "ITV 1", "UK: ITV +1 HD / UK| ENT"); asks(uk("UK: ITV 1 HD"), "ITV +1", "UK: ITV 1 HD / UK| ENT")
        val both = uk("UK: ITV +1 FHD", "UK: ITV 1 HD")
        assertEquals("UK: ITV 1 HD", both.name("ITV1")); assertEquals("UK: ITV +1 FHD", both.name("itv+1")); assertEquals("UK: ITV +1 FHD", both.name("ITV HD +1"))
    }

    @Test fun countries() {
        val two = listOf(id("US: DISCOVERY HD", "US| ENT", null), id("UK: DISCOVERY HD", "UK| ENT", null))
        assertEquals("UK: DISCOVERY HD", BringMatcher(two, "GB").name("Discovery")); assertEquals("US: DISCOVERY HD", BringMatcher(two, "US").name("Discovery"))
        assertEquals("UK: DISCOVERY HD", BringMatcher(two, "US").name("GB: Discovery"))
        asks(BringMatcher(listOf(id("PL: DISCOVERY HD", "PL| ENT", null))), "Discovery", "PL: DISCOVERY HD / PL| ENT")
        asks(BringMatcher(listOf(id("DISCOVERY", "SPANISH", null))), "Discovery", "DISCOVERY / SPANISH")
        mapOf("UK| NEWS" to "UK", "ENGLISH (UK)" to "UK", "LOCAL STATIONS (USA)" to "US", "ENGLISH" to null, "SPANISH" to "ES", "FR: CINEMA" to "FR", "SPORTS" to null, "HINDI" to "HINDI")
            .forEach { (s, c) -> assertEquals(s, c, BringNames.sectionCountry(s)) }
    }

    /** Any text at all is read in one pass and never throws. */
    @Test fun oddTextIsSafeAndQuick() {
        assertEquals(listOf("ESPN"), BringNames.read("1. ".repeat(3_990) + "ESPN").names)
        val r = java.util.Random(45)
        val bits = listOf("(", ")", "[", "]", "[x]", "1.", "(12)", "99999.", " ", "\t", "-", "\u2022", "\uD83D\uDCFA", "\uD83D", "\uDCFA", "ESPN", "+", "+1", "&", ":", "|", "\u0301", "\u1D34\u1D30", "\u202E", "\n", ",", "\u0130", "\u00DF", ".")
        val m = matcher(); val t = System.nanoTime()
        repeat(3_000) { val s = buildString { repeat(r.nextInt(40)) { append(bits[r.nextInt(bits.size)]) } }; BringNames.read(s).names.forEach { n -> assertTrue(n.length <= BringNames.MAX_LEN); m.match(n) } }
        listOf("[", "(", "1", "1. ", "[ ] ", "(1) ", "- ", "\uD83D", "+", "((((1.").forEach { BringNames.read(it.repeat(12_000 / it.length)) }
        assertTrue("quick", (System.nanoTime() - t) / 1_000_000 < 10_000)
    }

    private fun BringMatcher.name(typed: String) = match(typed).found?.name

    // ---------------------------------------------------------------- reading the list

    @Test fun readsLinesCommasBulletsAndNumbers() {
        val r = BringNames.read("ESPN\n\n  - CNN \n\u2022 HGTV\n1. Food Network\n2) TNT\n(3) TLC\n[x] AMC\n206\n\u2022\nespn\nFox News, A&E; USA Network\n206\tESPN 2")
        assertEquals(listOf("ESPN", "CNN", "HGTV", "Food Network", "TNT", "TLC", "AMC", "Fox News", "A&E", "USA Network", "206 ESPN 2"), r.names)
        assertFalse(r.cut)
        assertEquals(emptyList<String>(), BringNames.read(" \n , ;; \n 12 \n --- ").names)
    }

    @Test fun limitsHold() {
        val r = BringNames.read((1..500).joinToString("\n") { "Channel name $it" })
        assertEquals(BringNames.MAX_NAMES, r.names.size); assertTrue(r.cut)
        assertEquals(BringNames.MAX_LEN, BringNames.read("x".repeat(5_000)).names.single().length)
        val big = BringNames.read("a, ".repeat(100_000))
        assertTrue(big.cut); assertEquals(1, big.names.size)
        assertEquals("invisible characters go", listOf("ESPN"), BringNames.read("\u202EES\u200BPN\u0000\u0007").names)
        assertEquals("markup is only text", listOf("<script>alert(1)</script>"), BringNames.read("<script>alert(1)</script>").names)
    }

    // ---------------------------------------------------------------- cleaning

    @Test fun cleaning() {
        fun k(s: String) = BringNames.clean(s).key
        listOf("US: ESPN 2 HD", "US | ESPN2 FHD", "[US] espn 2 4K", "US - ESPN 2", "(US) ESPN 2 UHD", "VIP | US: ESPN 2", "ESPN 2 (Backup 2)", "ESPN 2 \u1D32\u1D34\u1D30".replace("\u1D32", "\u1DA0"), "ESPN 2 US")
            .forEach { assertEquals(it, "ESPN2", k(it)) }
        assertEquals("TELEUNO", k("T\u00E9l\u00E9 Uno"))
        assertEquals("HBOEAST", k("US: HBO (East) HD")); assertEquals("HBOWEST", k("HBO Pacific"))
        assertEquals("AANDE", k("A&E HD")); assertEquals("AANDE", k("a and e"))
        assertEquals("AMCPLUS", k("AMC+")); assertEquals("AMC", k("AMC HD+"))
        assertEquals("CSPAN", k("C-SPAN")); assertEquals("FOXSPORTS1", k("Fox Sports One"))
        assertEquals("USANETWORK", k("USA Network")); assertEquals("5USA", k("5 USA"))
        assertEquals("US", BringNames.clean("USA: ESPN").country); assertEquals("UK", BringNames.clean("UK | ESPN").country); assertNull(BringNames.clean("ESPN").country)
    }

    // ---------------------------------------------------------------- matching

    @Test fun exactCleanedAndShortForms() {
        val m = matcher()
        mapOf(
            "US: ESPN HD" to "US: ESPN HD", "espn" to "US: ESPN HD", "ESPN2" to "US: ESPN 2 FHD", "ESPN 2" to "US: ESPN 2 FHD", "ESPNU" to "US: ESPNU HD", "ESPNews" to "US: ESPN NEWS HD",
            "FS1" to "US: FOX SPORTS 1 HD", "Fox Sports One" to "US: FOX SPORTS 1 HD", "Fox News" to "US: FOX NEWS CHANNEL HD", "FBN" to "US: FOX BUSINESS HD",
            "A & E" to "US: A&E HD", "AMC" to "US: AMC HD", "AMC Plus" to "US: AMC+ HD", "HGTV" to "US: HGTV \u1D34\u1D30", "Food" to "US: FOOD NETWORK HD", "Hallmark" to "US: HALLMARK CHANNEL HD",
            "The History Channel" to "US: HISTORY CHANNEL HD", "Nat Geo" to "US: NATIONAL GEOGRAPHIC HD", "National Geographic Wild" to "US: NAT GEO WILD HD", "USA" to "US: USA NETWORK HD",
            "Nick" to "US: NICKELODEON HD", "E!" to "US: E! ENTERTAINMENT HD", "HBO Pacific" to "US: HBO WEST HD", "CBS" to "US: CBS HD", "MLB Network" to "US: MLB NETWORK HD", "HBO East" to "US: HBO EAST HD",
            "TLC" to "US: TLC HD", "UK: Sky News" to "UK: SKY NEWS HD",
        ).forEach { (typed, want) -> assertEquals(typed, want, m.name(typed)) }
    }

    @Test fun channelNumbersAreDropped() {
        val m = matcher()
        listOf("206 ESPN", "ESPN 206", "#206 ESPN", "ch 206 ESPN", "ESPN (206)", "206: ESPN", "ESPN - 206").forEach { assertEquals(it, "US: ESPN HD", m.name(it)) }
        assertEquals("a small number is part of the name", "US: ESPN 2 FHD", m.name("209 ESPN 2"))
    }

    @Test fun neverGuessesSilently() {
        val m = matcher()
        fun options(t: String) = m.match(t).also { assertNull("$t was ticked: ${it.found}", it.found) }.options.map { it.name }
        // Local stations: the one near this TV's time zone first, then the plain one.
        assertEquals(listOf("US: NBC 7 DENVER (KBBB)", "US: NBC HD", "US: NBC 4 SPRINGFIELD (KAAA)"), options("NBC"))
        assertEquals("and it says there are more", 2, m.match("NBC").more)
        assertEquals(listOf("US: ABC 9 DENVER (KDDD)", "US: ABC 5 SPRINGFIELD (WEEE)"), options("ABC"))
        assertEquals("US: NBC 4 SPRINGFIELD (KAAA)", options("NBC Springfield").first())
        assertEquals(listOf("US: NBC 12 RIVERTON (WCCC)"), options("WCCC"))
        // East or West left out, or only one of them here.
        assertEquals(listOf("US: HBO EAST HD", "US: HBO WEST HD", "ES: HBO HD"), options("HBO"))
        assertEquals(listOf("US: STARZ EAST HD"), options("Starz West"))
        // Two channels read the same without Network or TV.
        assertEquals(setOf("US: MLB NETWORK HD", "US: MLB TV"), options("MLB").toSet())
        // Misspelled.
        assertEquals("US: NICKELODEON HD", options("Nickelodian").first()); assertEquals("US: DISCOVERY CHANNEL HD", options("Discvery").first())
        // Another country's was asked for, and this service has only others.
        assertEquals(listOf("US: CNN HD"), options("UK: CNN"))
        assertEquals("UK: ESPN HD", m.name("UK: ESPN"))
        // Only in another country's list (review 1.45, L8); the same name ticks for a viewer there, whose TV says GB.
        assertEquals(listOf("UK: SKY NEWS HD"), options("Sky News")); assertEquals(listOf("5 USA"), options("5 USA")); assertEquals(listOf("T\u00E9l\u00E9 Uno"), options("Tele Uno"))
        listOf("GB", "UK").forEach { assertEquals(it, "UK: SKY NEWS HD", BringMatcher(lineup(), it).name("Sky News")) }
    }

    @Test fun missingIsMissing() {
        val m = matcher()
        listOf("Zebra Knitting Channel", "The Channel", "TV", "Network", "qqqq", "12", "!!!", "").forEach { assertEquals(it, BringMatch(null), m.match(it)) }
        assertEquals(BringMatch(null), BringMatcher(emptyList()).match("ESPN"))
    }

    @Test fun bestOfAChannelListedTwice() {
        val chans = listOf("4K" to "US: TNT 4K", "US| A" to "US: TNT SD", "US| B" to "US: TNT FHD", "US| C" to "US: TNT HD").map { (s, n) -> id(n, s, "tnt.us") }
        fun sid(i: Int) = chans[i].first.streamId
        assertEquals("FHD first when nothing is known", sid(2), BringMatcher(chans).match("tnt").found!!.id)
        assertEquals("the entry with more feeds behind it", sid(3), BringMatcher(chans, feeds = { if (it == sid(3)) 4 else 1 }).match("tnt").found!!.id)
        val seen = mapOf(sid(1) to FeedRecord(height = 576, watchSec = 600), sid(2) to FeedRecord(height = 1080, stalls = 5, watchSec = 600))
        assertEquals("one seen to play well beats one that stalls", sid(1), BringMatcher(chans, record = seen::get).match("tnt").found!!.id)
    }

    @Test fun repeatsLandOnce() {
        assertEquals(listOf("ESPN", "CNN"), matcher().matchAll(listOf("ESPN", "US: espn hd", "CNN", "206 ESPN")).map { it.first })
    }

    /** The messy list of the spec: 30 names the way people write them, one to pick, one missing. */
    @Test fun messyListOfThirty() {
        val text = """
            My channels:
            1. ESPN
            2. espn2
            3) Fox Sports One
            - CNN hd
            206 ESPNU
            ${"\u2022"} Food Network
            hgtv, A&E, AMC
            US | TNT
            usa network
            the history channel
            Nat Geo
            Nat Geo Wild
            Discovery
            TLC
            Hallmark
            Nick
            E!
            FOX NEWS
            Fox Business
            MSNBC
            bbc america
            HBO East
            Hallmark Mystery
            MLB Network
            ESPNews
            FS2
            NBC
            Zebra Knitting Channel
        """.trimIndent()
        val names = BringNames.read(text).names.drop(1) // "My channels:" is a heading
        assertEquals(30, names.size)
        val got = matcher().matchAll(names)
        assertEquals(28, got.count { it.second.found != null })
        assertEquals(listOf("NBC"), got.filter { it.second.found == null && it.second.options.isNotEmpty() }.map { it.first })
        assertEquals(listOf("Zebra Knitting Channel"), got.filter { it.second == BringMatch(null) }.map { it.first })
        assertTrue("a heading isn't a channel", matcher().match("My channels:").found == null)
    }

    @Test fun editDistance() {
        assertEquals(0, BringNames.edits("ABC", "ABC", 2)); assertEquals(1, BringNames.edits("ESPN", "EPSN", 1)); assertEquals(1, BringNames.edits("DISCVERY", "DISCOVERY", 2))
        assertEquals(3, BringNames.edits("AAAA", "BBBB", 2)); assertEquals(3, BringNames.edits("A", "ABCD", 2))
    }

    /** 15,000 channels and 200 lines. The bound is loose (CI and a busy Mac); the measured numbers are in spec.md "1.45". */
    @Test fun bigLineupIsQuick() {
        val words = listOf("Alpha", "Bravo", "Cedar", "Delta", "Ember", "Falcon", "Garnet", "Harbor", "Indigo", "Juniper", "Kestrel", "Lumen", "Meadow", "Nova", "Onyx", "Prairie", "Quartz", "Raven", "Summit", "Timber")
        val kinds = listOf("Sports", "News", "Movies", "Kids", "Music", "Drama", "Nature", "Comedy", "Classic", "Travel")
        val cc = listOf("US", "UK", "CA", "FR", "DE", "ES", "IT", "NL", "PL", "SE")
        val q = listOf("HD", "FHD", "4K", "SD", "HEVC")
        val chans = (0 until 15_000).map { i -> ch("${cc[i % 10]}: ${words[i / 10 % 20]} ${kinds[i / 200 % 10]} ${i / 2000 + 1} ${q[i % 5]}", "${cc[i % 10]}| ${kinds[i / 200 % 10]}") }
        val names = (0 until 200).map { i -> when (i % 4) { 0 -> "${words[i % 20]} ${kinds[i / 20]} ${i % 7 + 1}"; 1 -> "${words[i % 20].drop(1)} ${kinds[i / 20]} 3"; 2 -> "${i + 100} ${words[i % 20]} ${kinds[i / 20]}"; else -> "Missing thing $i" } }
        lateinit var m: BringMatcher
        repeat(3) { round ->
            val t0 = System.nanoTime(); m = BringMatcher(chans); val t1 = System.nanoTime(); val r = m.matchAll(names); val t2 = System.nanoTime()
            println("bring round $round: build ${(t1 - t0) / 1_000_000} ms, match ${(t2 - t1) / 1_000_000} ms, found ${r.count { it.second.found != null }}, pick ${r.count { it.second.options.isNotEmpty() }}, of ${r.size}")
            assertTrue("build and match under 8 s", (t2 - t0) / 1_000_000 < 8_000)
        }
        assertEquals(15_000, m.size)
        // Every channel with the same name can't make it crawl either.
        val same = (0 until 15_000).map { ch("NBC $it TOWN") }
        val t = System.nanoTime(); BringMatcher(same).matchAll(List(200) { "NBC Town $it" }); assertTrue((System.nanoTime() - t) / 1_000_000 < 15_000)
    }
}
