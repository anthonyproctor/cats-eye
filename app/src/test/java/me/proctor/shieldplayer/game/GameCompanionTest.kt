package me.proctor.shieldplayer.game

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream

/** Game Companion (1.9) scores side: fake ESPN JSON only, no network. */
class GameCompanionTest {
    @After fun reset() = GameData.reset()

    private fun team(id: String, abbr: String, loc: String, name: String, score: String?, logo: String = "https://a.espncdn.com/i/teamlogos/nfl/500/$abbr.png") =
        """{"id":"$id","abbr":"x","team":{"id":"$id","abbreviation":"$abbr","displayName":"$loc $name","name":"$name","location":"$loc","logo":"$logo"},"score":${score?.let { "\"$it\"" } ?: "null"},"records":[{"summary":"7-4"}]}"""

    private fun event(id: String, home: String, away: String, state: String = "in", detail: String = "4:12 - 3rd", extra: String = "") =
        """{"id":"$id","date":"2026-11-29T18:00Z","name":"x","shortName":"y","competitions":[{"competitors":[${home.replace("\"abbr\":\"x\"", "\"homeAway\":\"home\"")},${away.replace("\"abbr\":\"x\"", "\"homeAway\":\"away\"")}],
           "situation":{"downDistanceText":"2nd & 7 at PIT 35","possession":"7","lastPlay":{"text":"Nix pass complete"}},"odds":[{"details":"PIT -3.5","overUnder":44.5}]$extra}],
           "status":{"displayClock":"4:12","period":3,"type":{"state":"$state","shortDetail":"$detail"}}}"""

    private val den = team("7", "DEN", "Denver", "Broncos", "7")
    private val pit = team("23", "PIT", "Pittsburgh", "Steelers", "3")
    private val det = team("8", "DET", "Detroit", "Lions", "0")
    private val gb = team("9", "GB", "Green Bay", "Packers", "0")
    private val car = team("29", "CAR", "Carolina", "Panthers", "10", logo = "https://evil.example/logo.png")
    private val nfl = """{"events":[${event("401", pit, den)},${event("402", gb, det, "pre", "Sun 2:25 PM")},${event("403", car, gb, "post", "Final")}, "junk", {"id":"bad"}]}"""

    @Test fun parsesScoreboardDefensively() {
        val games = EspnScores.parseScoreboard(League.NFL, nfl)!!
        assertEquals(listOf("401", "402", "403"), games.map { it.id })
        val g = games[0]
        assertEquals("DEN 7 · PIT 3", g.scoreLine)
        assertEquals("2nd & 7 at PIT 35", g.downDistance)
        assertEquals("DEN", g.possession)
        assertEquals("PIT -3.5", g.odds?.details)
        assertEquals("20261129", g.dateCode())
        assertTrue(g.live)
        assertNull(games[2].home.logo) // logos only from ESPN's CDN
        assertEquals("DET at GB", games[1].scoreLine)
        assertNull(EspnScores.parseScoreboard(League.NFL, "not json"))
        assertEquals(emptyList<Game>(), EspnScores.parseScoreboard(League.NFL, """{"events":"nope"}"""))
    }

    @Test fun matchesByChannelNameThenGuideTitleElseAsks() {
        val games = EspnScores.parseScoreboard(League.NFL, nfl)!!
        assertEquals("402", (GameMatch.match("NFL DETROIT LIONS", null, games) as GameMatch.Result.One).game.id)
        assertEquals("401", (GameMatch.match("FOX 31 HD", "Denver Broncos at Pittsburgh Steelers", games) as GameMatch.Result.One).game.id)
        assertEquals("401", (GameMatch.match("CBS", "NFL: DEN @ PIT", games) as GameMatch.Result.One).game.id)
        // Packers play twice in this list: the live-or-only rule fails, so it asks.
        val pick = GameMatch.match("NFL GREEN BAY PACKERS", null, games)
        assertTrue(pick is GameMatch.Result.Pick)
        assertEquals(GameMatch.Result.RedZone, GameMatch.match("NFL RedZone HD", null, games))
        assertTrue(GameMatch.match("ESPN", null, games) is GameMatch.Result.Pick) // nothing named: Which game?
        assertEquals(GameMatch.Result.None, GameMatch.match("NHL Avalanche", null, games))
        // Whole words only, and league hints keep Carolina Panthers (NFL) apart from Florida Panthers (NHL).
        assertFalse(GameMatch.mentions("SUPERLIONS TV", games[1].away, League.NFL))
        assertEquals(GameMatch.Result.None, GameMatch.match("NHL PANTHERS", null, games))
        // Long provider names are cut before matching.
        assertTrue(GameMatch.match("x".repeat(100_000) + " Lions", null, games) !is GameMatch.Result.One)
    }

    @Test fun summaryStatsPlaysOdds() {
        val s = """{"boxscore":{"teams":[{"team":{"abbreviation":"DEN"},"statistics":[{"label":"1st Downs","displayValue":"12"},{"label":"Total Yards","displayValue":"240"}]},
            {"team":{"abbreviation":"PIT"},"statistics":[{"label":"1st Downs","displayValue":"9"}]}]},
            "drives":{"previous":[{"plays":[{"text":"Kickoff","clock":{"displayValue":"15:00"},"period":{"number":1}}]}],"current":{"plays":[{"text":"TD Broncos","scoringPlay":true}]}},
            "pickcenter":[{"provider":{"name":"Book"},"details":"PIT -3","overUnder":44,"homeTeamOdds":{"moneyLine":-160},"awayTeamOdds":{"moneyLine":140}}]}"""
        val sum = EspnScores.parseSummary(s, "DEN", "PIT")!!
        assertEquals(StatLine("1st Downs", "12", "9"), sum.stats[0])
        assertEquals("-", sum.stats[1].home)
        assertEquals(listOf("TD Broncos", "Kickoff"), sum.plays.map { it.text }) // newest first
        assertTrue(sum.plays[0].scoring)
        assertEquals("-160", sum.odds?.homeMoneyline)
    }

    @Test fun spoilerDelayHoldsPlaysStatsAndOddsToo() { // release check M7
        var now = 2_000_000L
        GameData.clock = { now }
        val early = """{"drives":{"current":{"plays":[{"text":"Kickoff"}]}}}"""
        val late = """{"drives":{"current":{"plays":[{"text":"TD Broncos","scoringPlay":true}]}}}"""
        var body = early
        val game = EspnScores.parseScoreboard(League.NFL, nfl)!!.first { it.id == "401" }
        GameData.fetch = { _, _ -> body }
        GameData.summary(game, 0)
        now += 30_000; body = late
        assertEquals("TD Broncos", GameData.summary(game, 0)!!.plays.first().text) // what ESPN says now
        assertEquals("Kickoff", GameData.delayedSummary(game, 20_000)!!.plays.first().text) // what the panel may show
        assertNull(GameData.delayedSummary(game, 60_000))
        assertEquals("TD Broncos", GameData.delayedSummary(game, 0)!!.plays.first().text)
    }

    @Test fun whichGamePickerTakesFocusAndKeepsIt() { // 1.13 QA 59 and 63: Down zapped while the picker was up
        assertTrue(CompanionRules.pickerTakesFocus(open = true, hasGame = false, choices = 3, redZone = false, blocked = false))
        assertTrue(CompanionRules.pickerTakesFocus(open = true, hasGame = false, choices = 3, redZone = true, blocked = false))
        assertFalse(CompanionRules.pickerTakesFocus(open = true, hasGame = false, choices = 3, redZone = false, blocked = true)) // the channel editor owns the keys
        assertFalse(CompanionRules.pickerTakesFocus(open = false, hasGame = false, choices = 3, redZone = false, blocked = false))
        assertFalse(CompanionRules.pickerTakesFocus(open = true, hasGame = true, choices = 0, redZone = false, blocked = false))
        for (d in listOf("Up", "Down", "Right")) assertTrue(d, CompanionRules.panelKeepsFocus(d))
        assertFalse(CompanionRules.panelKeepsFocus("Left"))
    }

    @Test fun boundedParsingSurvivesHostileAnswers() {
        // 5 MB body: refused while reading, never buffered whole.
        assertNull(EspnHttp.readCapped(ByteArrayInputStream(ByteArray(5 * 1024 * 1024) { 'a'.code.toByte() }), EspnScores.SCOREBOARD_CAP))
        // Depth 10,000: refused before the recursive parser sees it.
        assertNull(GameJson.parseObj("[".repeat(10_000) + "]".repeat(10_000)))
        assertNull(EspnScores.parseScoreboard(League.NFL, """{"events":""" + "[".repeat(10_000) + "]".repeat(10_000) + "}"))
        // A 1 MB string is cut to the field's bound.
        val big = event("404", pit, den).replace("\"Nix pass complete\"", "\"" + "z".repeat(1024 * 1024) + "\"")
        val g = EspnScores.parseScoreboard(League.NFL, """{"events":[$big]}""")!!.single()
        assertTrue(g.lastPlay!!.length <= 200)
        // 10,000 rows: no crash, and at most 120 events are ever kept.
        val junk = (1..10_000).joinToString(",") { """{"id":"$it"}""" }
        assertEquals(0, EspnScores.parseScoreboard(League.NFL, """{"events":[$junk]}""")!!.size)
        val rows = (1..1_000).joinToString(",") { event(it.toString(), pit, den) }
        assertEquals(120, EspnScores.parseScoreboard(League.NFL, """{"events":[$rows]}""")!!.size)
        // Odd numbers and types degrade to nothing.
        assertNull(GameJson.s(mapOf("a" to listOf(1)), "a"))
        assertNull(EspnScores.summaryUrl(League.NFL, "../../x"))
    }

    @Test fun onlyPinnedHttpsHost() {
        assertTrue(EspnHttp.allowed("https://site.api.espn.com/apis/site/v2/sports/football/nfl/scoreboard"))
        for (u in listOf("http://site.api.espn.com/x", "https://evil.example/x", "https://u:p@site.api.espn.com/x", "https://site.api.espn.com:8443/x"))
            assertFalse(u, EspnHttp.allowed(u))
        assertNull(EspnHttp.get("https://evil.example/", 100))
        assertTrue(EspnScores.espnLogo("https://a.espncdn.com/x.png"))
        assertFalse(EspnScores.espnLogo("https://espncdn.com.evil.example/x.png"))
        assertFalse(EspnScores.espnLogo("http://a.espncdn.com/x.png"))
    }

    @Test fun spoilerDelayShowsOnlyWhatIsOldEnough() {
        val b = SpoilerBuffer<String>(maxItems = 5, maxAgeMs = 60_000)
        b.add(1_000, "a"); b.add(20_000, "b"); b.add(40_000, "c")
        assertEquals("c", b.view(40_000, 0))
        assertEquals("b", b.view(50_000, 30_000))
        assertNull(b.view(20_000, 30_000)) // nothing old enough: never something ahead
        repeat(20) { b.add(50_000L + it, "x$it") }
        assertEquals(5, b.size())
    }

    @Test fun cachesAreBoundedByCountAndBytes() {
        val c = BoundedCache<Int, String>(maxCount = 3, maxBytes = 100)
        for (i in 1..10) c.put(i, "v", 10, 0)
        assertEquals(3, c.size())
        assertNull(c.get(1))
        c.put(99, "big", 90, 0)
        assertTrue(c.bytes <= 100)
        c.put(100, "huge", 101, 0)
        assertNull(c.get(100))
    }

    @Test fun gameDataSingleFlightBackgroundAndBackoff() {
        var now = 1_000_000L
        GameData.clock = { now }
        var calls = 0
        GameData.fetch = { _, _ -> calls++; nfl }
        GameData.foreground = false
        assertNull(GameData.scoreboard(League.NFL)) // backgrounded: no call
        assertEquals(0, calls)
        GameData.foreground = true
        assertEquals(3, GameData.scoreboard(League.NFL)!!.size)
        GameData.scoreboard(League.NFL); GameData.scoreboard(League.NFL)
        assertEquals(1, calls) // cached
        now += 25_000
        assertEquals("DEN 7 · PIT 3", GameData.delayed("401", 20_000)!!.scoreLine)
        assertNull(GameData.delayed("401", 30_000))
        // ESPN down: the last good answer stays, and calls back off up to 10 minutes.
        GameData.fetch = { _, _ -> calls++; null }
        val waits = ArrayList<Long>()
        repeat(12) { now += 700_000; assertNotNull(GameData.scoreboard(League.NFL)); waits += GameData.retryInMs(League.NFL) }
        assertEquals(10 * 60_000L, waits.max())
        // One in flight at most.
        GameData.reset(); GameData.clock = { now }
        val gate = java.util.concurrent.CountDownLatch(1)
        var n = 0
        GameData.fetch = { _, _ -> n++; gate.await(); nfl }
        val t = Thread { GameData.scoreboard(League.NFL) }.apply { start() }
        Thread.sleep(200)
        assertNull(GameData.scoreboard(League.NFL)) // the second caller doesn't start another fetch
        gate.countDown(); t.join()
        assertEquals(1, n)
        assertTrue(GameData.cacheSizes().third <= 20)
    }

    @Test fun backoffCapsAtTenMinutes() {
        val b = Backoff()
        repeat(30) { b.failed(0) }
        assertEquals(10 * 60_000L, b.waitMs(0))
        b.ok(); assertTrue(b.ready(0))
    }

    @Test fun companionRulesAndPrefsMap() {
        assertEquals(true to false, CompanionRules.onTune(CompanionMode.CHIP, mine = true, perGame = null))
        assertEquals(true to true, CompanionRules.onTune(CompanionMode.MY_TEAMS, true, null))
        assertEquals(true to false, CompanionRules.onTune(CompanionMode.MY_TEAMS, false, null))
        assertEquals(false to false, CompanionRules.onTune(CompanionMode.OFF, true, null))
        assertEquals(false to false, CompanionRules.onTune(CompanionMode.ANY_SPORTS, true, false))
        assertEquals(true to true, CompanionRules.onTune(CompanionMode.OFF, false, true))
        assertEquals(CompanionMode.CHIP, CompanionMode.DEFAULT)
        assertEquals(120, CompanionRules.slower(115)); assertEquals(0, CompanionRules.faster(5))
        var s: String? = null
        for (i in 1..60) s = SmallMap.put(s, "g$i", "1", 50)
        assertEquals(50, SmallMap.parse(s).size)
        assertFalse(SmallMap.parse(s).containsKey("g1"))
        assertFalse(SmallMap.safeKey("a=b;c"))
    }
}
