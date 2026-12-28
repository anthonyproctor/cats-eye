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
 * gc-fix: Sports Now shows one card per game. Made-up event channel names and guide titles in the shapes providers
 * use (no real lineup). The owner's private capture, when it is on this Mac, is read by [privateCaptureIfPresent]
 * only; nothing from it is committed.
 */
class GameGroupsTest {
    companion object {
        // Sunday night, 8:20 PM ET kickoff.
        val KICK = java.time.ZonedDateTime.of(2026, 11, 29, 20, 20, 0, 0, java.time.ZoneId.of("America/New_York")).toInstant().toEpochMilli()
        fun team(id: String, abbr: String, name: String, city: String) = GameTeam(id, abbr, name, "$city $name", city, "7", null, null)
        val LV = team("13", "LV", "Raiders", "Las Vegas"); val CLE = team("5", "CLE", "Browns", "Cleveland")
        val SF = team("25", "SF", "49ers", "San Francisco"); val DAL = team("6", "DAL", "Cowboys", "Dallas")
        val LAR = team("14", "LAR", "Rams", "Los Angeles"); val LAC = team("24", "LAC", "Chargers", "Los Angeles")
        val SEA = team("26", "SEA", "Seahawks", "Seattle"); val KC = team("12", "KC", "Chiefs", "Kansas City")
        fun game(id: String, away: GameTeam, home: GameTeam, start: Long, state: String = "in") =
            Game(id, League.NFL, start, "${away.displayName} at ${home.displayName}", "${away.abbr} @ ${home.abbr}", state, "Q2 4:12", "4:12", 2, home, away, null, null, null, null, null)
        val SNF = game("401", LV, CLE, KICK)
        val LATE = game("402", SF, DAL, KICK + 3 * 3600_000L, "pre")
        val LAG = game("403", LAR, SEA, KICK - 4 * 3600_000L)
        val LAC_KC = game("404", LAC, KC, KICK - 4 * 3600_000L)
        val board = listOf(SNF, LATE, LAG, LAC_KC)
    }

    private var n = 0
    private fun item(name: String, title: String, section: String = "NFL", start: Long = KICK / 1000 - 600, stop: Long = KICK / 1000 + 4 * 3600): SportsItem {
        val c = Channel("s${n++}", name, "c", null)
        val (tag, ev) = SportsDetect.classify(section, title, null, name) ?: (SportTag.OTHER to false)
        return SportsItem(c, tag, title, start, stop, ev, false, section)
    }

    @Test fun normalizeDropsSuperscriptsAndColonSpaces() {
        assertEquals("NFL Football: Las Vegas Raiders at Cleveland Browns", GameGroups.normalize("NFL Football : Las Vegas Raiders at Cleveland Browns ᴸᶦᵛᵉ"))
        assertEquals("Raiders at Browns", GameGroups.normalize("Raiders  at Browns²"))
        assertEquals("日本テレビー", GameGroups.normalize("日本テレビー")) // other scripts' modifier letters stay
    }

    @Test fun everyShapeOfTheSameGameIsOneCard() {
        val items = listOf(
            item("NFL 03: Las Vegas Raiders vs Cleveland Browns 8:20PM", "NFL 03: Las Vegas Raiders vs Cleveland Browns 8:20PM"),
            item("SNF: Raiders at Browns", "Sunday Night Football", "SPORTS"),
            item("USA NBC HD", "NFL Football: Raiders at Browns", "LOCAL"),
            item("SPORTS ACTION HD", "NFL Football : Las Vegas Raiders at Cleveland Browns ᴸᶦᵛᵉ", "SPORTS"),
            item("CA SPORTS 4", "LV @ CLE", "SPORTS"),
            item("NFL RedZone", "NFL RedZone"),
            item("SPORTS DESK", "Sports Desk Tonight", "SPORTS"),
        )
        val cards = GameGroups.group(items, board)
        assertEquals(SNF, cards[0].game)
        assertEquals(5, cards[0].feeds.size)
        assertEquals(listOf("NFL RedZone", "SPORTS DESK"), cards.drop(1).map { it.best.channel.name })
        assertTrue(cards.drop(1).all { it.game == null && it.feeds.size == 1 })
    }

    @Test fun teamChannelsWithNoGuideJoinTheirLiveGame() {
        val items = listOf(item("SPORTS ACTION HD", "NFL Football: Las Vegas Raiders at Cleveland Browns"))
        val idle = listOf(Channel("t1", "NFL CLEVELAND BROWNS", "c", null) to "NFL", Channel("t2", "NFL LAS VEGAS RAIDERS", "c", null) to "NFL",
            Channel("t3", "NFL DALLAS COWBOYS", "c", null) to "NFL") // Dallas hasn't kicked off: stays out
        val cards = GameGroups.group(items, board, idle)
        assertEquals(1, cards.size)
        assertEquals(listOf("SPORTS ACTION HD", "NFL CLEVELAND BROWNS", "NFL LAS VEGAS RAIDERS"), cards[0].feeds.map { it.channel.name })
    }

    /** A doubleheader: both games fit the evening programme's window. The one that's on, else the one that starts nearest. */
    @Test fun aDoubleheadersSecondGameIsItsOwn() {
        val first = game("501", LV, CLE, KICK - 5 * 3600_000L, "post"); val second = game("502", LV, CLE, KICK + 300_000L)
        val evening = item("SPORTS ACTION HD", "Las Vegas Raiders at Cleveland Browns", start = KICK / 1000, stop = KICK / 1000 + 3 * 3600)
        assertEquals(second, GameGroups.gameFor(evening, listOf(first, second)))
        val soon = second.copy(state = "pre")
        assertEquals("not on yet: still the second", soon, GameGroups.gameFor(evening, listOf(first, soon)))
        val long = first.copy(state = "in")
        assertEquals("the first ran long", long, GameGroups.gameFor(evening, listOf(long, soon)))
    }

    @Test fun sameTeamsOnAnotherDayNeverMerge() {
        // Last week's game between the same teams on a replay channel: outside the window, so not tonight's card.
        val replay = item("NFL REPLAY", "NFL Football: Raiders at Browns", start = KICK / 1000 - 7 * 86400, stop = KICK / 1000 - 7 * 86400 + 3 * 3600)
        assertNull(GameGroups.gameFor(replay, board))
        val cards = GameGroups.group(listOf(replay, item("NBC", "NFL Football: Raiders at Browns")), board)
        assertEquals(2, cards.size)
        assertEquals(1, cards[0].feeds.size)
    }

    @Test fun sharedCityIsNotEnoughAndOneTeamIsNotEnough() {
        // "Los Angeles" names two teams: the nickname has to say which.
        assertNull(GameGroups.gameFor(item("FOX", "NFL Football: Los Angeles at Seattle", start = LAG.startMs!! / 1000), board))
        assertEquals(LAG, GameGroups.gameFor(item("FOX", "NFL Football: Rams at Seattle", start = LAG.startMs!! / 1000), board))
        assertNull(GameGroups.gameFor(item("BROWNS TALK", "Browns Postgame Live"), board))
    }

    @Test fun bestFeedLeadsTheCard() {
        val items = listOf(item("A", "NFL Football: Raiders at Browns"), item("B", "NFL Football: Raiders at Browns"))
        val cards = GameGroups.group(items, board) { l -> l.sortedByDescending { it.name } }
        assertEquals("B", cards[0].best.channel.name)
    }

    @Test fun chipKeepsAGameIfAnyFeedHasTheSport() {
        val cards = GameGroups.group(listOf(item("NBC", "NFL Football: Raiders at Browns", "LOCAL"), item("Golf", "PGA Tour Golf", "SPORTS")), board)
        assertEquals(1, GameGroups.filter(cards, SportTag.NFL).size)
    }

    @Test fun aCollegeGameIsUnderCollegeWhateverItsChannelIsCalled() { // 1.44, office TV: under NHL, on "AHL COLORADO EAGLES"
        val tol = GameTeam("2649", "TOL", "Rockets", "Toledo Rockets", "Toledo", "13", null, null); val gaso = GameTeam("290", "GASO", "Eagles", "Georgia Southern Eagles", "Georgia Southern", "21", null, null)
        val bowl = game("501", tol, gaso, KICK).copy(league = League.NCAAF)
        val i = item("AHL COLORADO EAGLES", "Toledo Rockets at Georgia Southern Eagles", "US| LIVE EVENTS")
        assertEquals(SportTag.NHL, i.tag)
        val cards = GameGroups.group(listOf(i), board + bowl)
        assertEquals("501", cards.single().game!!.id)
        assertEquals(1, GameGroups.filter(cards, SportTag.COLLEGE).size); assertEquals(0, GameGroups.filter(cards, SportTag.NHL).size)
    }

    /** The owner's capture from tonight (local only, never committed): how many game cards it makes, and which channels. */
    @Test fun privateCaptureIfPresent() {
        val f = java.io.File(System.getProperty("user.home"), ".cache/cats-eye-realdata/sports-now-snf.json")
        assumeTrue(f.isFile)
        val root = MiniJson.parse(f.readText()) as Map<*, *>
        val zone = java.time.ZoneId.of("America/New_York")
        val fmt = java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")
        fun sec(s: Any?) = java.time.LocalDateTime.parse(s as String, fmt).atZone(zone).toEpochSecond()
        val now = java.time.ZonedDateTime.of(2026, 11, 29, 23, 11, 0, 0, zone).toEpochSecond() // 21:11 MST capture
        val items = ArrayList<SportsItem>(); val idle = ArrayList<Pair<Channel, String?>>()
        (root["channels"] as List<*>).forEachIndexed { i, e ->
            e as Map<*, *>
            val c = Channel("r$i", e["name"] as String, e["category"] as String, null)
            val cat = e["category"] as String?
            val on = (e["now"] as List<*>).map { it as Map<*, *> }.firstOrNull { sec(it["start"]) <= now && now < sec(it["end"]) }
            if (on == null) { if (cat?.let { SportsDetect.categoryTag(it) } != null) idle += c to cat; return@forEachIndexed }
            SportsDetect.classify(cat, on["title"] as String, null, c.name)?.let { (tag, ev) -> items += SportsItem(c, tag, on["title"] as String, sec(on["start"]), sec(on["end"]), ev, false, cat) }
        }
        val cards = GameGroups.group(SportsNowPlan.order(items), listOf(SNF.copy(startMs = KICK)), idle)
        val games = cards.filter { it.game != null }
        println("private capture: ${items.size} on now, ${cards.size} cards, ${games.size} game cards")
        games.forEach { g -> println("  ${g.game!!.shortName}: ${g.feeds.joinToString { it.channel.name }}") }
        assertEquals(1, games.size)
        assertEquals(8, games[0].feeds.size) // six channels with the game in the guide, plus both team channels
    }
}
