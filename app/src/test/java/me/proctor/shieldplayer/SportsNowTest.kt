package me.proctor.shieldplayer

import me.proctor.shieldplayer.guide.GuideBuilder
import me.proctor.shieldplayer.guide.GuideCache
import me.proctor.shieldplayer.guide.Xmltv
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 1.14 Sports Now: detection from made-up (but real-looking) provider and guide names, ordering, chips, the guide filter. */
class SportsNowTest {
    // A varied fixture of fake provider section names, the way providers spell them.
    private val sportsSections = mapOf(
        "US| NFL GAMES" to SportTag.NFL, "UK | NFL GAME PASS" to SportTag.NFL, "NFL SUNDAY TICKET" to SportTag.NFL, "RedZone" to SportTag.NFL,
        "US| NBA LEAGUE PASS" to SportTag.NBA, "WNBA" to SportTag.NBA, "CA| NHL CENTRE ICE" to SportTag.NHL, "AHL Hockey TV" to SportTag.NHL,
        "MLB EXTRA INNINGS" to SportTag.MLB, "US| NCAAF" to SportTag.COLLEGE, "College Basketball HD" to SportTag.COLLEGE, "|EN| BIG TEN PLUS" to SportTag.COLLEGE,
        "UK | PREMIER LEAGUE" to SportTag.SOCCER, "ES: LaLiga TV" to SportTag.SOCCER, "MX - LIGA MX" to SportTag.SOCCER, "DE: Bundesliga" to SportTag.SOCCER,
        "UFC FIGHT PASS" to SportTag.FIGHT, "PPV Boxing" to SportTag.FIGHT, "F1 TV" to SportTag.MOTOR, "NASCAR" to SportTag.MOTOR,
        "Golf Pass" to SportTag.GOLF, "TENNIS CHANNEL+" to SportTag.TENNIS,
        "US| SPORTS" to SportTag.OTHER, "ESPN+" to SportTag.OTHER, "AR - beIN SPORTS" to SportTag.OTHER, "FR: SPORT" to SportTag.OTHER, "CRICKET" to SportTag.OTHER,
    )
    private val notSports = listOf("US| NEWS", "UK | ENTERTAINMENT", "AR - MOVIES", "FR: CINEMA", "KIDS", "Transport Docs", "DOCUMENTARIES", "MUSIC", "24/7 SITCOMS", "Adult Sports XXX")

    @Test fun providerSectionsAreSportsWithTheRightSport() {
        for ((name, tag) in sportsSections) assertEquals(name, tag, SportsDetect.categoryTag(name))
        for (name in notSports) assertNull(name, SportsDetect.categoryTag(name))
    }

    /** The owner's provider's live section labels (labels only, no account details): plain names, no prefixes. */
    @Test fun plainSectionNamesFromARealLineup() {
        val sports = mapOf("SPORTS" to SportTag.OTHER, "PPV" to SportTag.OTHER, "UFC FIGHT PASS" to SportTag.FIGHT, "ESPN+" to SportTag.OTHER,
            "SPORTSNET+" to SportTag.OTHER, "NFL" to SportTag.NFL, "NHL" to SportTag.NHL, "AHL" to SportTag.NHL, "OHL" to SportTag.NHL,
            "QMJHL" to SportTag.NHL, "NBA" to SportTag.NBA, "WNBA" to SportTag.NBA, "MLB" to SportTag.MLB, "DAZN" to SportTag.OTHER,
            "SOCCER" to SportTag.SOCCER, "EPL" to SportTag.SOCCER, "SERIE A" to SportTag.SOCCER, "MLS" to SportTag.SOCCER,
            "PEACOCK" to SportTag.OTHER, "FORMULA 1" to SportTag.MOTOR)
        for ((n, tag) in sports) assertEquals(n, tag, SportsDetect.categoryTag(n))
        val other = listOf("ENGLISH", "LOCAL CHANNELS (US)", "ENGLISH (UK)", "24/7", "MUSIC", "KIDS", "FRENCH", "ARABIC", "CARIBBEAN", "GREEK",
            "ITALY", "POLISH", "PORTUGAL/BRAZIL", "SPANISH", "FILIPINO", "CHINESE", "FOR ADULTS")
        for (n in other) assertNull(n, SportsDetect.categoryTag(n))
        // Living room review #17 (1.17): the language and country names are offered as groups now (Settings said this
        // lineup had none, right above FRENCH and GREEK); no sports section is.
        val groups = SectionPrefix.detect(sports.keys.toList() + other, emptyList(), emptyList()).map { it.prefix }.toSet()
        assertEquals(setOf("ENGLISH", "FRENCH", "ARABIC", "CARIBBEAN", "GREEK", "ITALY", "POLISH", "PORTUGAL", "SPANISH", "FILIPINO", "CHINESE"), groups)
    }

    @Test fun guideCategoriesAndTitles() {
        assertTrue(SportsDetect.epgIsSports("Sports"))
        assertTrue(SportsDetect.epgIsSports("Football"))
        assertTrue(SportsDetect.epgIsSports("Sports event"))
        assertTrue(SportsDetect.epgIsSports("Ice Hockey"))
        assertFalse(SportsDetect.epgIsSports("News"))
        assertFalse(SportsDetect.epgIsSports("Movie / Drama"))
        assertFalse(SportsDetect.epgIsSports(null))
        assertEquals(SportTag.NFL, SportsDetect.programmeTag("NFL Football: Broncos at Chiefs", "Sports"))
        assertEquals(SportTag.COLLEGE, SportsDetect.programmeTag("College Football: Badgers vs. Wolverines", null))
        assertEquals(SportTag.SOCCER, SportsDetect.programmeTag("Premier League: Arsenal v Chelsea", "Football"))
        assertEquals(SportTag.NHL, SportsDetect.programmeTag("Avalanche at Stars", "Ice Hockey"))
        assertNull(SportsDetect.programmeTag("Evening News", "News"))
        assertEquals(SportTag.SOCCER, SportsDetect.programmeTag("Desert Cup: Oasis FC v Dune United", "Football"))
    }

    @Test fun gamesVersusShowsAboutSport() {
        assertTrue(SportsDetect.isEvent("NFL Football: Broncos at Chiefs", null))
        assertTrue(SportsDetect.isEvent("DEN @ PIT", null))
        assertTrue(SportsDetect.isEvent("Nuggets vs. Bucks", null))
        assertTrue(SportsDetect.isEvent("MLB Baseball", null))
        assertTrue(SportsDetect.isEvent("UFC 310: Prelims", null))
        assertTrue(SportsDetect.isEvent("Live Rugby", "Sports event"))
        assertFalse(SportsDetect.isEvent("NFL Live", null))
        assertFalse(SportsDetect.isEvent("Sports Center Tonight", null))
        assertFalse(SportsDetect.isEvent("NBA Highlights", null))
        assertFalse(SportsDetect.isEvent("Pregame Show", null))
        assertFalse(SportsDetect.isEvent("Paid Programming", "Sports"))
    }

    @Test fun classifyKeepsNewsChannelsOutButLocalStationGamesIn() {
        // A local station outside any sports section showing a game counts.
        assertEquals(SportTag.NFL to true, SportsDetect.classify("US| LOCALS", "NFL Football: Broncos at Chiefs", null))
        // A news channel's sports segment doesn't.
        assertNull(SportsDetect.classify("US| NEWS", "Sports Tonight", null))
        assertNull(SportsDetect.classify("US| NEWS", "Evening News", "News"))
        // A sports section's talk show is "other sports programming".
        assertEquals(SportTag.NFL to false, SportsDetect.classify("US| NFL GAMES", "NFL Live", null))
        // The guide filing a sports-section programme as a movie wins, unless it's a game.
        assertNull(SportsDetect.classify("US| SPORTS", "Feature Film", "Movie"))
        // Filler never counts.
        assertNull(SportsDetect.classify("US| SPORTS", "Paid Programming", null))
        // A guide that files a programme on a general channel under sports counts.
        assertEquals(SportTag.OTHER to false, SportsDetect.classify("US| ENTERTAINMENT", "World Darts", "Sports"))
        // No programme known: nothing to list.
        assertNull(SportsDetect.classify("US| SPORTS", null, null))
    }

    @Test fun titlePreCheck() {
        assertTrue(SportsDetect.titleLooksSporty("NFL Football: Broncos at Chiefs"))
        assertTrue(SportsDetect.titleLooksSporty("NHL: Avalanche at Stars"))
        assertFalse(SportsDetect.titleLooksSporty("Live at the Apollo"))
        assertFalse(SportsDetect.titleLooksSporty("Morning Brief"))
    }

    private fun ch(id: String, n: Int) = Channel(id, "Chan $id", "c", n, null, null)
    private fun item(id: String, tag: SportTag, start: Long, event: Boolean, mine: Boolean = false, n: Int = 1) =
        SportsItem(ch(id, n), tag, "t$id", start, start + 3600, event, mine, "US| SPORTS")

    @Test fun orderIsMyTeamsThenGamesByStartThenTheRest() {
        val items = listOf(
            item("talk", SportTag.OTHER, 100, event = false),
            item("late", SportTag.NBA, 300, event = true),
            item("early", SportTag.NHL, 200, event = true),
            item("mine", SportTag.NFL, 400, event = true, mine = true),
            item("early", SportTag.NHL, 200, event = true), // the same channel twice (a custom group) shows once
        )
        assertEquals(listOf("mine", "early", "late", "talk"), SportsNowPlan.order(items).map { it.channel.streamId })
        assertEquals(listOf("mine", "early", "late"), SportsNowPlan.soon(items).map { it.channel.streamId })
    }

    @Test fun chipsAndFilter() {
        val items = listOf(item("a", SportTag.SOCCER, 1, true), item("b", SportTag.NFL, 1, true), item("c", SportTag.NFL, 1, false))
        assertEquals(listOf(null, SportTag.NFL, SportTag.SOCCER), SportsNowPlan.chips(items))
        assertEquals(listOf("b", "c"), SportsNowPlan.filter(items, SportTag.NFL).map { it.channel.streamId })
        assertEquals(3, SportsNowPlan.filter(items, null).size)
        assertEquals(setOf(me.proctor.shieldplayer.game.League.NFL), SportsNowPlan.leagues(items))
    }

    @Test fun badgesSayReplayAndStartingNow() {
        // Living room 1.17 item 11: a Final game airing again was LIVE; "IN 0 MIN".
        assertEquals("REPLAY", SportsBadge.of(true, true, "Wolves at Kings", gameFinal = true, startSec = 0, nowSec = 0).second)
        assertEquals("REPLAY", SportsBadge.of(true, false, "NFL Replay: Raiders at Browns", false, 0, 0).second)
        assertEquals("LIVE", SportsBadge.of(true, true, "Wolves at Kings", false, 0, 0).second)
        assertEquals("STARTING NOW", SportsBadge.of(false, true, "x", false, 1_000, 1_000).second)
        assertEquals("IN 9 MIN", SportsBadge.of(false, true, "x", false, 1_540, 1_000).second)
    }

    @Test fun sportsOnlySkipsChannelsWithNoGuideData() {
        // Living room 1.17 #10: "Sports only" jumped to F1 TV with no guide data.
        val secs = listOf("F1" to listOf(ch("2592", 2592)), "US| SPORTS" to listOf(ch("216", 216), ch("217", 217)))
        val sports = setOf("2592", "216", "217")
        val s = GuideFilter.apply(secs, GuideFilter.SPORTS, { it.streamId in sports }, emptyList(), hasGuide = { it.streamId != "2592" })
        assertEquals(listOf("216", "217"), s.flatMap { it.second }.map { it.streamId })
        // None has data: all of them, as before (better than an empty guide).
        val none = GuideFilter.apply(secs, GuideFilter.SPORTS, { it.streamId in sports }, emptyList(), hasGuide = { false })
        assertEquals(3, none.sumOf { it.second.size })
        assertEquals(listOf("All", "Sports", "Favorites"), GuideFilter.entries.map { it.chip })
    }

    @Test fun guideFilterNarrowsAndDropsEmptySections() {
        val secs = listOf("US| SPORTS" to listOf(ch("1", 1), ch("2", 2)), "US| NEWS" to listOf(ch("3", 3)), "US| LOCALS" to listOf(ch("4", 4)))
        val sports = setOf("1", "4")
        assertEquals(secs, GuideFilter.apply(secs, GuideFilter.ALL, { it.streamId in sports }, emptyList()))
        val s = GuideFilter.apply(secs, GuideFilter.SPORTS, { it.streamId in sports }, emptyList())
        assertEquals(listOf("US| SPORTS", "US| LOCALS"), s.map { it.first })
        assertEquals(listOf("1"), s[0].second.map { it.streamId })
        val f = GuideFilter.apply(secs, GuideFilter.FAVORITES, { false }, listOf("3"))
        assertEquals(listOf("Favorites"), f.map { it.first })
        // 1.40.1: Favorites follows the profile's order (the Home row's), across the provider's sections.
        val o = GuideFilter.apply(secs, GuideFilter.FAVORITES, { false }, listOf("4", "1", "3", "gone"))
        assertEquals(listOf("Favorites" to listOf("4", "1", "3")), o.map { (n, l) -> n to l.map { it.streamId } })
        assertEquals(emptyList<Any>(), GuideFilter.apply(secs, GuideFilter.FAVORITES, { false }, emptyList()))
        assertEquals(GuideFilter.SPORTS, GuideFilter.ALL.next())
        assertEquals(GuideFilter.ALL, GuideFilter.FAVORITES.next())
        assertEquals(GuideFilter.ALL, GuideFilter.parse("nonsense"))
        assertEquals(GuideFilter.SPORTS, GuideFilter.parse("SPORTS"))
    }

    @Test fun xmltvCategoryIsParsedKeptAndCached() {
        val xml = """<tv><programme start="20261129180000 +0000" stop="20261129210000 +0000" channel="x"><title>NFL Football: Broncos at Chiefs</title><category lang="en">Sports</category><category>Football</category></programme>
            <programme start="20261129210000 +0000" stop="20261129220000 +0000" channel="x"><title>Evening News</title></programme></tv>"""
        val b = GuideBuilder(null, 0, Long.MAX_VALUE, null)
        Xmltv.parse(java.io.StringReader(xml), b)
        val g = b.build(System.currentTimeMillis(), null)
        val l = g.list("x")!!
        assertEquals("Sports", g.category(l, 0)) // the first category
        assertNull(g.category(l, 1))
        val dir = java.nio.file.Files.createTempDirectory("guide").toFile()
        try {
            GuideCache.write(dir, g)
            val back = GuideCache.read(dir)!!
            assertEquals("Sports", back.category(back.list("x")!!, 0))
            assertNull(back.category(back.list("x")!!, 1))
        } finally { dir.deleteRecursively() }
    }

    /** Review L2: "AFC Championship" in the NFL section was filed under Soccer. */
    @Test fun afcPlayoffsAreNfl() {
        assertEquals(SportTag.NFL to true, SportsDetect.classify("US| NFL", "AFC Championship: Chiefs at Bills", null))
        assertEquals(SportTag.NFL, SportsDetect.categoryTag("NFC Wild Card"))
        assertEquals(SportTag.SOCCER, SportsDetect.categoryTag("Premier League: AFC Bournemouth v Arsenal"))
    }
}
