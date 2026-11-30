package me.proctor.shieldplayer

import me.proctor.shieldplayer.game.Game
import me.proctor.shieldplayer.game.GameTeam
import me.proctor.shieldplayer.game.League
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Living room review #11: a podcast and local news filed as sports, NBA and NHL games under "More sports", and
 * generic "College Football" duplicates. Made-up channel names and guide titles in the shapes providers use.
 */
class SportsClassifyTest {
    @Test fun podcastsNewsAndTalkAreNotSportsEvenOnASportsChannel() {
        assertNull(SportsDetect.classify("US| LOCALS", "Channel 7 Family News at 10PM", null, "KXYZ 7"))
        assertNull(SportsDetect.classify("CA| SPORTS", "The Morning Puck Podcast", null, "SPORTS RADIO 590"))
        assertNull(SportsDetect.classify("US| SPORTS", "Sports Talk Tonight", "Sports", "REGIONAL SPORTS 2"))
        assertNull(SportsDetect.classify(null, "Evening News at 6", "News", "LOCAL 4"))
        // A game still counts on a news channel when the guide says it's a game.
        assertEquals(SportTag.NFL to true, SportsDetect.classify("US| LOCALS", "NFL Football: Raiders at Browns", null, "KXYZ 7"))
        // "at 49ers" is a team, not a time.
        assertTrue(SportsDetect.isEvent("Cowboys at 49ers", null))
        assertTrue(!SportsDetect.isEvent("Family News at 10PM", null))
    }

    @Test fun leagueFromTheTeamsBeforeGenericSportsWords() {
        assertEquals(SportTag.NBA, SportsDetect.classify("US| SPORTS", "Denver Nuggets at Toronto Raptors", null, "REGIONAL SPORTS 1")?.first)
        assertEquals(SportTag.NHL, SportsDetect.classify("CA| SPORTS", "Vancouver Canucks vs. Boston Bruins", null, "SPORTS CA 3")?.first)
        assertEquals(SportTag.NHL, SportsDetect.classify("US| SPORTS", "Kings at Bruins", null, "RSN")?.first) // Kings alone is ambiguous
        assertEquals(SportTag.NBA, SportsDetect.classify("US| SPORTS", "Kings at Lakers", null, "RSN")?.first)
        assertEquals(SportTag.NHL, SportsDetect.leagueByTeams("Kings at Panthers")) // Kings (NBA, NHL) and Panthers (NFL, NHL): NHL
        assertNull(SportsDetect.leagueByTeams("Giants at Cardinals")) // NFL or MLB: unknown, left to the guide or ESPN
        // The EPG's own league word still wins.
        assertEquals(SportTag.NBA, SportsDetect.classify("US| NFL GAMES", "NBA Basketball: Nuggets at Raptors", null, "NFL 3")?.first)
    }

    private fun team(id: String, abbr: String, name: String, city: String) = GameTeam(id, abbr, name, "$city $name", city, "7", null, null)

    @Test fun anEspnMatchNamesTheLeague() {
        val den = team("7", "DEN", "Nuggets", "Denver"); val tor = team("28", "TOR", "Raptors", "Toronto")
        val start = 1_780_000_000_000L
        val g = Game("9", League.NBA, start, "Denver Nuggets at Toronto Raptors", "DEN @ TOR", "in", "Q4 5:00", "5:00", 4, tor, den, null, null, null, null, null)
        val c = Channel("a", "SPORTS 12", "x", null)
        val item = SportsItem(c, SportTag.OTHER, "Nuggets @ Raptors Live", start / 1000 - 600, start / 1000 + 3 * 3600, true, false, "US| SPORTS")
        val cards = GameGroups.group(listOf(item), listOf(g))
        assertEquals(SportTag.NBA, cards.single().feeds.single().tag)
        assertEquals(1, GameGroups.filter(cards, SportTag.NBA).size)
    }

    @Test fun genericDuplicatesCollapseByTimeSlotAndChannelGroup() {
        fun it(id: String, title: String, section: String, start: Long = 1000) =
            SportsItem(Channel(id, "COLLEGE EXTRA $id", "x", null), SportTag.COLLEGE, title, start, start + 3600 * 3, false, false, section)
        val rest = listOf(it("1", "College Football", "US| COLLEGE"), it("2", "College Football", "US| COLLEGE"), it("3", "College Football ", "US| COLLEGE"),
            it("4", "College Football", "US| COLLEGE"), it("5", "College Football", "US| COLLEGE", start = 9000), it("6", "College Football", "CA| SPORTS"))
        val cards = GameGroups.group(rest, emptyList())
        assertEquals(3, cards.size) // four at 1000 in one group are one card; a later slot and another group stay apart
        assertEquals(4, cards.first().feeds.size)
    }

    /** The owner's capture (local only, never committed): no news or podcasts, no generic duplicates. */
    @Test fun privateCaptureIfPresent() {
        val f = java.io.File(System.getProperty("user.home"), ".cache/cats-eye-realdata/sports-now-snf.json")
        assumeTrue(f.isFile)
        val root = MiniJson.parse(f.readText()) as Map<*, *>
        val zone = java.time.ZoneId.of("America/New_York")
        val fmt = java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")
        fun sec(s: Any?) = java.time.LocalDateTime.parse(s as String, fmt).atZone(zone).toEpochSecond()
        val now = java.time.ZonedDateTime.of(2026, 11, 29, 23, 11, 0, 0, zone).toEpochSecond()
        val items = ArrayList<SportsItem>()
        (root["channels"] as List<*>).forEachIndexed { i, e ->
            e as Map<*, *>
            val cat = e["category"] as String?
            val on = (e["now"] as List<*>).map { it as Map<*, *> }.firstOrNull { sec(it["start"]) <= now && now < sec(it["end"]) } ?: return@forEachIndexed
            SportsDetect.classify(cat, on["title"] as String, null, e["name"] as String)?.let { (tag, ev) ->
                items += SportsItem(Channel("r$i", e["name"] as String, cat ?: "", null), tag, on["title"] as String, sec(on["start"]), sec(on["end"]), ev, false, cat)
            }
        }
        val cards = GameGroups.group(SportsNowPlan.order(items), emptyList())
        println("private capture (#11): ${items.size} on now, ${cards.size} cards, by sport " + items.groupingBy { it.tag }.eachCount())
        assertTrue("no news, podcasts or talk", items.none { !it.event && SportsDetect.isNewsOrTalk(it.title) })
        val keys = cards.map { c -> c.best.let { "${GameGroups.normalize(it.title).lowercase()}|${it.start}|${it.section}" } }
        assertEquals("no generic duplicates", keys.size, keys.toSet().size)
        assertTrue("games with two NBA or NHL teams aren't More sports", items.none { it.tag == SportTag.OTHER && SportsDetect.leagueByTeams(it.title) != null })
    }
}
