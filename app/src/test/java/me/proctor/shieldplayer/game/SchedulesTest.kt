package me.proctor.shieldplayer.game

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.ZoneId

/**
 * 1.31 schedules and league pages. Fixtures in test/resources/schedules are ESPN's public JSON captured with curl on
 * 2026-12-12 and trimmed (fewer events and rows, logos cut to one); nothing private. 1.32: the six leaders_*.json are
 * fresh captures of 2026-12-13 (v3 leaders?limit=5 and soccer statistics?limit=5) trimmed to the headline categories,
 * five leaders each, keeping the athlete id, headshot href and team logo.
 */
class SchedulesTest {
    private fun fx(n: String) = javaClass.getResource("/schedules/$n")!!.readText()
    private fun ms(iso: String) = Instant.parse(iso).toEpochMilli()
    private val denver = ZoneId.of("America/Denver")
    /** Sat 2026-12-12, 11 PM in Denver. */
    private val now = ms("2026-12-13T06:00:00Z")

    @After fun tidy() = ScheduleData.reset()

    // ------------------------------------------------------------------ team schedules and networks

    @Test fun teamScheduleParsesSidesTimesAndHomeMarketNetwork() {
        val avs = HouseTeam.of("nhl.col", "Avalanche").single()
        val l = SchedJson.fixtures(avs.path, fx("schedule_nhl_col.json")) { ComingUp.isTeam(it, avs) }!!
        assertEquals(4, l.size)
        val next = l[1]
        assertEquals("401892929", next.id)
        assertEquals(ms("2026-12-15T02:00:00Z"), next.startMs)
        assertEquals("COL", next.home.abbr); assertEquals("UTA", next.away.abbr)
        assertEquals("Mammoth at Avalanche", next.title)
        assertEquals("pre", next.state)
        // National is only ESPN+ streaming; the Avs are home, so their home market's TV wins.
        assertEquals("Altitude Sports", next.network)
        assertEquals("post", l[0].state)
    }

    @Test fun nationalTvBeatsEverythingAndEmptyBroadcastsGiveNoNetwork() {
        val nuggets = HouseTeam.of("nba.den", "Nuggets").single()
        val l = SchedJson.fixtures(nuggets.path, fx("schedule_nba_den.json")) { ComingUp.isTeam(it, nuggets) }!!
        assertEquals("NBC", l[0].network)
        assertNull(l[1].network) // ESPN had no broadcast for ATL at DEN
    }

    @Test fun pickNetworkOrder() {
        val c = listOf(SchedJson.Cast("Streaming", "National", "ESPN+"), SchedJson.Cast("TV", "Away", "Utah 16"), SchedJson.Cast("TV", "Home", "Altitude"))
        assertEquals("Altitude", SchedJson.pickNetwork(c, "home"))
        assertEquals("Utah 16", SchedJson.pickNetwork(c, "away"))
        assertEquals("ESPN+", SchedJson.pickNetwork(c, null))
        assertEquals("ABC", SchedJson.pickNetwork(c + SchedJson.Cast("TV", "National", "ABC"), "home"))
        assertNull(SchedJson.pickNetwork(emptyList()))
    }

    @Test fun scoreboardBroadcastNamesShape() {
        val l = SchedJson.fixtures(SportLeague.EPL.path, fx("scoreboard_epl_month.json"))!!
        assertEquals(6, l.size)
        assertEquals("Peacock", l[0].network)
        assertEquals("USA Net", l[2].network)
        assertEquals("Bournemouth at Arsenal", l[4].title)
    }

    @Test fun collegeKeyMeansFootballAndMensBasketball() {
        val t = HouseTeam.of("ncaa.wis", "Wisconsin Badgers")
        assertEquals(listOf("football/college-football", "basketball/mens-college-basketball"), t.map { it.path })
        assertTrue(t.all { it.scheduleId == "275" })
        assertEquals(2, t.map { it.cardKey }.distinct().size)
        assertTrue(HouseTeam.of("ncaa.nowhere", "x").isEmpty())
        assertTrue(HouseTeam.of("nfl.../x", "x").isEmpty())
        assertEquals("football/nfl", HouseTeam.of("nfl.gb", "Packers").single().path)
    }

    @Test fun brokenJsonIsNothingNotACrash() {
        assertNull(SchedJson.fixtures("football/nfl", "{not json"))
        assertNull(SchedJson.fixtures("football/nfl", null))
        assertEquals(emptyList<Fixture>(), SchedJson.fixtures("football/nfl", """{"events":[{"id":"x"},{"id":"1","competitions":[{}]}]}"""))
        assertNull(StandingsParse.parse(SportLeague.NFL, "[]"))
        assertNull(LeadersParse.parse(SportLeague.NBA, ""))
        assertNull(F1Parse.weekends("{"))
        assertNull(SeasonParse.fromScoreboard("nope", now))
    }

    // ------------------------------------------------------------------ Coming Up ordering

    private fun sched(key: String, label: String, file: String): Pair<HouseTeam, List<Fixture>> {
        val t = HouseTeam.of(key, label).first()
        return t to SchedJson.fixtures(t.path, fx(file)) { ComingUp.isTeam(it, t) }!!
    }

    @Test fun comingUpIsNextGamePerTeamSoonestFirst() {
        val cards = ComingUp.build(listOf(sched("nba.den", "Nuggets", "schedule_nba_den.json"), sched("nhl.col", "Avalanche", "schedule_nhl_col.json"),
            sched("nfl.den", "Broncos", "schedule_nfl_den.json")), now)
        assertEquals(listOf("401873112", "401892929", "401910116"), cards.map { it.fixture.id }) // Sun DEN@NYJ, Mon UTA@COL, Tue DEN@POR
        assertEquals("nfl.den", cards[0].teams.single().key)
    }

    @Test fun comingUpKeepsStartedGamesUntilOverAndDropsFarOnes() {
        // The Badgers' regular season is over; the bowl is 20 days out (past the 14-day horizon).
        val wis = HouseTeam.of("ncaa.wis", "Wisconsin Badgers").first()
        val reg = SchedJson.fixtures(wis.path, fx("schedule_cfb_wis.json"))!!
        val post = SchedJson.fixtures(wis.path, fx("schedule_cfb_wis_post.json"))!!
        assertTrue(ComingUp.build(listOf(wis to reg + post), now).isEmpty())
        // Ten days before it, it shows.
        assertEquals("401874432", ComingUp.build(listOf(wis to reg + post), ms("2026-12-23T17:00:00Z")).single().fixture.id)
        // Broncos kick off at 11 AM: at 11:01 (live) and 3 PM (final) the card stays, so it can go LIVE then Final;
        // 5 h 31 min in (3.5 h plus 2) the next game takes its place. ESPN's "post" drops it at once.
        val b = sched("nfl.den", "Broncos", "schedule_nfl_den.json")
        assertEquals("401873112", ComingUp.build(listOf(b), ms("2026-12-13T18:01:00Z")).single().fixture.id)
        assertEquals("401873112", ComingUp.build(listOf(b), ms("2026-12-13T22:00:00Z")).single().fixture.id)
        assertEquals("401873137", ComingUp.build(listOf(b), ms("2026-12-13T23:31:00Z")).single().fixture.id)
        val done = b.first to b.second.map { if (it.id == "401873112") it.copy(state = "post") else it }
        assertEquals("401873137", ComingUp.build(listOf(done), ms("2026-12-13T20:00:00Z")).single().fixture.id)
    }

    // ------------------------------------------------------------------ live games: upcoming -> live -> final, and OK

    private fun ch(id: String, name: String) = me.proctor.shieldplayer.Channel(id, name, "1", null)
    private fun item(c: me.proctor.shieldplayer.Channel, title: String) =
        me.proctor.shieldplayer.SportsItem(c, me.proctor.shieldplayer.SportTag.OTHER, title, 0, 1, true, false, null)
    private fun gteam(abbr: String, score: String?) = GameTeam(abbr, abbr, abbr, abbr, abbr, score, null, null)
    private fun board(id: String, state: String, a: String, h: String) =
        Game(id, League.NFL, ms("2026-12-13T18:00:00Z"), "", "", state, if (state == "post") "Final" else "Q2", "7:00", 2, gteam("NYJ", h), gteam("DEN", a), null, null, null, null, null)

    @Test fun phaseUpcomingLiveFinalFromTheBoardElseTheClock() {
        val f = SchedJson.fixtures("football/nfl", fx("schedule_nfl_den.json"))!!.first() // DEN at NYJ, 11 AM Denver
        val kick = f.startMs
        assertEquals(LiveLink.Phase.UPCOMING, LiveLink.phase(f, kick - 60_000))
        assertEquals(LiveLink.Phase.LIVE, LiveLink.phase(f, kick + 60_000))
        assertEquals(LiveLink.Phase.FINAL, LiveLink.phase(f, kick + 211 * 60_000L))
        // ESPN's minute copy wins over the clock: still "pre" (a late start), live, or final early.
        assertEquals(LiveLink.Phase.UPCOMING, LiveLink.phase(f, kick + 60_000, board(f.id, "pre", "0", "0")))
        assertEquals(LiveLink.Phase.LIVE, LiveLink.phase(f, kick + 300 * 60_000L, board(f.id, "in", "7", "3")))
        assertEquals(LiveLink.Phase.FINAL, LiveLink.phase(f, kick + 60 * 60_000L, board(f.id, "post", "24", "17")))
        assertEquals(LiveLink.Phase.FINAL, LiveLink.phase(f.copy(state = "post"), kick))
        assertEquals("DEN 7 \u00B7 NYJ 3 \u00B7 Q2", LiveLink.scoreLine(board(f.id, "in", "7", "3")))
        assertEquals("Final \u00B7 DEN 24 \u00B7 NYJ 17", LiveLink.scoreLine(board(f.id, "post", "24", "17")))
        assertNull(LiveLink.scoreLine(null))
    }

    @Test fun okInEachState() {
        assertEquals(LiveLink.Action.REMIND, LiveLink.action(LiveLink.Phase.UPCOMING, false))
        assertEquals(LiveLink.Action.REMIND, LiveLink.action(LiveLink.Phase.UPCOMING, true))
        assertEquals(LiveLink.Action.TUNE, LiveLink.action(LiveLink.Phase.LIVE, true))
        assertEquals(LiveLink.Action.NOT_ON_CHANNELS, LiveLink.action(LiveLink.Phase.LIVE, false))
        assertEquals(LiveLink.Action.NOTHING, LiveLink.action(LiveLink.Phase.FINAL, true))
        assertEquals(LiveLink.Action.NOTHING, LiveLink.action(LiveLink.Phase.FINAL, false))
    }

    @Test fun liveGameFindsSportsNowsCard() {
        val f = SchedJson.fixtures("football/nfl", fx("schedule_nfl_den.json"))!!.first()
        val cbs = me.proctor.shieldplayer.SportsCard(board(f.id, "in", "7", "3"), listOf(item(ch("9", "US: CBS Denver"), "NFL Football: Broncos at Jets")))
        val other = me.proctor.shieldplayer.SportsCard(board("999", "in", "0", "0"), listOf(item(ch("8", "US: FOX"), "NFL Football")))
        assertEquals(cbs, LiveLink.cardFor(f, listOf(other, cbs))) // by ESPN's game id
        assertNull(LiveLink.cardFor(f, listOf(other))) // "Not on your channels"
        // Premier League (no ESPN board here): Sports Now's unmatched card naming both clubs.
        val epl = SchedJson.fixtures(SportLeague.EPL.path, fx("scoreboard_epl_month.json"))!!.first { it.id == "401878746" } // BOU at ARS
        val usa = me.proctor.shieldplayer.SportsCard(null, listOf(item(ch("5", "US: USA Network"), "Premier League: Bournemouth vs. Arsenal")))
        val half = me.proctor.shieldplayer.SportsCard(null, listOf(item(ch("6", "UK: Sky Sports"), "Arsenal: The Story")))
        assertEquals(usa, LiveLink.cardFor(epl, listOf(half, usa)))
        assertNull(LiveLink.cardFor(epl, listOf(half)))
        // 1.44: ESPN's short name is "Purdue FW"; the guide writes the school out.
        fun side(id: String, short: String, place: String, nick: String) = """{"homeAway":"%s","team":{"id":"$id","abbreviation":"${short.take(3)}","shortDisplayName":"$short","location":"$place","displayName":"$place $nick"}}"""
        val cbb = SchedJson.fixture(SportLeague.MBB_PATH, me.proctor.shieldplayer.game.GameJson.parseObj(
            """{"id":"401","date":"2026-12-23T01:00Z","competitions":[{"competitors":[${side("275", "Wisconsin", "Wisconsin", "Badgers").format("home")},${side("2870", "Purdue FW", "Purdue Fort Wayne", "Mastodons").format("away")}]}]}""")!!)!!
        val btn = me.proctor.shieldplayer.SportsCard(null, listOf(item(ch("4", "BIG TEN NETWORK HD"), "Purdue Fort Wayne at Wisconsin")))
        assertEquals(btn, LiveLink.cardFor(cbb, listOf(half, btn)))
        assertEquals("Purdue FW at Wisconsin", cbb.title)
        assertEquals("", f.home.place) // a pro team's city may be two teams'
        // F1: the session's programme names Formula 1 or the Grand Prix.
        val w = F1Parse.weekends(fx("f1_2027.json"))!!.first()
        val f1 = me.proctor.shieldplayer.SportsCard(null, listOf(item(ch("7", "US: ESPN 2"), "Formula 1: Bahrain Grand Prix, Race")))
        assertEquals(f1, LiveLink.cardForF1(w, listOf(half, f1)))
        assertNull(LiveLink.cardForF1(w, listOf(half)))
    }

    @Test fun oneCardWhenTwoOfHisTeamsPlayEachOther() {
        val f = SchedJson.fixtures("football/nfl", fx("schedule_nfl_den.json"))!!.first()
        val den = HouseTeam.of("nfl.den", "Broncos").single(); val nyj = HouseTeam("nfl.nyj", "football/nfl", "nyj", "Jets")
        val cards = ComingUp.build(listOf(den to listOf(f), nyj to listOf(f)), now)
        assertEquals(1, cards.size)
        assertEquals(listOf("nfl.den", "nfl.nyj"), cards.single().teams.map { it.key })
    }

    // ------------------------------------------------------------------ time labels

    @Test fun timeLabelsInLocalTime() {
        assertEquals("Tomorrow 11:00 AM", SchedTime.label(ms("2026-12-13T18:00:00Z"), now, denver, false))
        assertEquals("Today 7:00 PM", SchedTime.label(ms("2026-12-13T02:00:00Z"), ms("2026-12-12T20:00:00Z"), denver, false))
        assertEquals("Mon 7:00 PM", SchedTime.label(ms("2026-12-15T02:00:00Z"), now, denver, false))
        assertEquals("Mon 19:00", SchedTime.label(ms("2026-12-15T02:00:00Z"), now, denver, true))
        assertEquals("Sat Dec 19 1:00 PM", SchedTime.label(ms("2026-12-19T20:00:00Z"), now, denver, false))
        // No time yet: the day is ESPN's US Eastern day, not the evening before in Denver.
        assertEquals("Fri Feb 19 · time TBD", SchedTime.label(ms("2027-02-19T05:00:00Z"), now, denver, false, timeKnown = false))
        assertEquals("Feb 19", SchedTime.date(ms("2027-02-19T05:00:00Z"), SchedTime.EASTERN))
    }

    // ------------------------------------------------------------------ seasons and the Leagues row

    @Test fun seasonFromScoreboard() {
        val nfl = SeasonParse.fromScoreboard(fx("scoreboard_nfl_week.json"), now)!!
        assertTrue(nfl.inSeason); assertNull(nfl.line(SportLeague.NFL))
        val mlb = SeasonParse.fromScoreboard(fx("scoreboard_mlb_offseason.json"), now)!!
        assertFalse(mlb.inSeason); assertTrue(mlb.preseason)
        assertEquals("Spring training Feb 19", mlb.line(SportLeague.MLB))
        assertEquals("Starts Mar 26", Season(false, ms("2027-03-26T17:00:00Z")).line(SportLeague.MLB))
        // No events: the calendar's first future day.
        val cal = SeasonParse.fromScoreboard("""{"leagues":[{"calendar":["2026-08-21T07:00Z","2027-08-20T07:00Z"]}],"events":[]}""", now)!!
        assertEquals(ms("2027-08-20T07:00:00Z"), cal.nextMs)
        assertEquals("Off season", Season(false, null).line(SportLeague.NHL))
        // Between match days ESPN's board can be empty: a calendar day within 10 days is still the season.
        assertTrue(SeasonParse.fromScoreboard("""{"leagues":[{"calendar":["2026-12-12T08:00Z","2026-12-13T08:00Z"]}],"events":[]}""", now)!!.inSeason)
    }


    /** 1.43: the Tuesday between NFL weeks: last week's games are done, next week's aren't on the board. */
    @Test fun betweenFootballWeeksIsStillTheSeason() {
        val board = """{"season":{"type":2},"leagues":[{"calendar":[
            {"label":"Preseason","value":"1","startDate":"2026-08-06T07:00Z","endDate":"2026-09-06T06:59Z"},
            {"label":"Regular Season","value":"2","startDate":"2026-09-06T07:00Z","endDate":"2027-01-13T07:59Z"},
            {"label":"Postseason","value":"3","startDate":"2027-01-13T08:00Z","endDate":"2027-02-16T07:59Z"},
            {"label":"Off Season","value":"4","startDate":"2027-02-16T08:00Z","endDate":"2027-08-06T06:59Z"}]}],
            "events":[{"id":"1","date":"2026-12-22T01:15Z","status":{"type":{"state":"post"}}}]}"""
        fun at(t: String) = SeasonParse.fromScoreboard(board, java.time.Instant.parse(t).toEpochMilli())!!
        assertTrue(at("2026-12-23T00:24:00Z").inSeason)
        assertTrue("between playoff rounds", at("2027-01-25T20:00:00Z").inSeason)
        assertFalse("spring", at("2027-03-20T20:00:00Z").inSeason)
        assertFalse("before preseason", at("2026-07-10T20:00:00Z").inSeason)
    }

    @Test fun leaguesRowPutsInSeasonFirstThenByStart() {
        val order = SeasonParse.order(mapOf(
            SportLeague.MLB to Season(false, ms("2027-02-19T05:00:00Z")), SportLeague.F1 to Season(false, ms("2027-03-12T11:30:00Z")),
            SportLeague.NFL to Season(true, null), SportLeague.EPL to Season(true, null), SportLeague.NBA to null, // unknown stays in place
        ))
        assertEquals(listOf(SportLeague.NFL, SportLeague.NBA, SportLeague.NHL, SportLeague.EPL, SportLeague.CFB, SportLeague.MLB, SportLeague.F1), order)
    }

    // ------------------------------------------------------------------ F1

    @Test fun f1WeekendsSessionsAndOffSeason() {
        val w = (F1Parse.weekends(fx("f1_2026.json"))!! + F1Parse.weekends(fx("f1_2027.json"))!!).sortedBy { it.startMs }
        val next = F1Parse.next(w, now)!!
        assertEquals("Gulf Air Bahrain GP", next.name)
        assertEquals(listOf("Practice 1", "Sprint qualifying", "Sprint", "Qualifying", "Race"), next.sessions.map { it.label })
        assertEquals("Apple TV", next.sessions.last().network)
        val s = F1Parse.season(w, now)
        assertFalse(s.inSeason)
        assertEquals("Next race Mar 12", s.line(SportLeague.F1))
        // During the Abu Dhabi weekend it's in season, and that weekend is "next".
        assertTrue(F1Parse.season(w, ms("2026-12-05T12:00:00Z")).inSeason)
        assertEquals("Etihad Airways Abu Dhabi GP", F1Parse.next(w, ms("2026-12-05T12:00:00Z"))!!.name)
    }

    // ------------------------------------------------------------------ standings

    @Test fun nflStandingsByDivisionSortedWithConferences() {
        val g = StandingsParse.parse(SportLeague.NFL, fx("standings_nfl.json"))!!
        assertEquals(listOf("AFC" to "AFC West", "NFC" to "NFC North"), g.map { it.conference to it.title })
        val west = g[0]
        assertEquals(listOf("W", "L", "T", "PCT", "STRK"), west.columns)
        // ESPN lists the Chargers (1-11) first; sorted by win percentage the 9-3 teams lead.
        assertEquals("LAC", west.rows.last().abbr)
        assertTrue(west.rows[0].abbr in setOf("DEN", "KC"))
        assertEquals(listOf(1, 2, 3, 4), west.rows.map { it.rank })
        val den = west.rows.first { it.abbr == "DEN" }
        assertEquals(listOf("9", "3", "0", ".750"), den.cells.take(4))
        assertEquals("Broncos", den.name)
    }

    @Test fun nhlSortsByPoints() {
        val g = StandingsParse.parse(SportLeague.NHL, fx("standings_nhl.json"))!!.single()
        assertEquals("West", g.conference)
        assertEquals(listOf("GP", "W", "L", "OTL", "PTS"), g.columns)
        val pts = g.rows.map { it.cells.last().toInt() }
        assertEquals(pts.sortedDescending(), pts)
        assertTrue(g.rows.any { it.abbr == "COL" })
    }

    @Test fun eplTableAndF1DriversConstructorsAndCfbAp() {
        val epl = StandingsParse.parse(SportLeague.EPL, fx("standings_epl.json"))!!.single()
        assertEquals("Table", epl.title)
        assertEquals(listOf("GP", "W", "D", "L", "GD", "PTS"), epl.columns)
        assertEquals("ARS", epl.rows[0].abbr); assertEquals("31", epl.rows[0].cells.last())
        val f1 = StandingsParse.parse(SportLeague.F1, fx("standings_f1.json"))!!
        assertEquals(listOf("Drivers", "Constructors"), f1.map { it.title })
        assertEquals(listOf("Drivers", "Constructors"), f1.map { it.conference })
        assertEquals("Kimi Antonelli", f1[0].rows[0].name); assertEquals("442", f1[0].rows[0].cells.single())
        assertEquals("Mercedes", f1[1].rows[0].name)
        val cfb = StandingsParse.parse(SportLeague.CFB, fx("rankings_cfb.json"))!!.single()
        assertEquals("AP Top 25", cfb.title)
        assertEquals(listOf(1, 2, 3, 4, 5), cfb.rows.map { it.rank })
    }

    // ------------------------------------------------------------------ leaders

    @Test fun leadersPickHeadlineStatsTopFive() {
        val nba = LeadersParse.parse(SportLeague.NBA, fx("leaders_nba.json"))!!
        assertEquals(listOf("Points per game", "Rebounds per game", "Assists per game"), nba.map { it.title })
        assertTrue(nba.all { it.leaders.size == 5 })
        assertEquals(StatLeader("Luka Doncic", "LAL", "35.9", "$C/i/headshots/nba/players/full/3945274.png&w=96&h=96&scale=crop",
            "$C/i/teamlogos/nba/500/lal.png&w=96&h=96"), nba[0].leaders[0])
        assertNull(LeadersParse.seasonName(fx("leaders_nba.json"))) // no current season in the fixture: say nothing
        val nfl = LeadersParse.parse(SportLeague.NFL, fx("leaders_nfl.json"))!!
        assertEquals(listOf("Passing yards", "Rushing yards", "Receiving yards", "Touchdowns"), nfl.map { it.title })
        val epl = LeadersParse.parse(SportLeague.EPL, fx("leaders_epl.json"))!!
        assertEquals(listOf("Goals", "Assists"), epl.map { it.title })
        assertEquals("Erling Haaland", epl[0].leaders[0].name); assertEquals("13", epl[0].leaders[0].value); assertEquals("MNC", epl[0].leaders[0].team)
        val f1 = LeadersParse.fromF1(StandingsParse.parse(SportLeague.F1, fx("standings_f1.json"))!!)
        assertEquals(listOf("Drivers, points", "Constructors, points"), f1.map { it.title })
        assertNull(LeadersParse.url(SportLeague.F1))
    }

    // ------------------------------------------------------------------ 1.32 leader faces

    /** ESPN's resizer prefix: every face and logo goes through it. */
    private val C = "https://a.espncdn.com/combiner/i?img="

    @Test fun leaderFacesUseThePayloadHrefInEveryLeagueWithHeadshots() {
        val cases = mapOf(
            SportLeague.NFL to ("leaders_nfl.json" to "nfl"), SportLeague.NBA to ("leaders_nba.json" to "nba"),
            SportLeague.MLB to ("leaders_mlb.json" to "mlb"), SportLeague.NHL to ("leaders_nhl.json" to "nhl"),
            SportLeague.CFB to ("leaders_cfb.json" to "college-football"),
        )
        cases.forEach { (lg, v) ->
            val cats = LeadersParse.parse(lg, fx(v.first))!!
            assertTrue(lg.key, cats.isNotEmpty())
            cats.flatMap { it.leaders }.forEach { ld ->
                val f = ld.face!!
                assertTrue("$lg $f", f.startsWith("$C/i/headshots/${v.second}/players/full/") && f.endsWith(".png&w=96&h=96&scale=crop"))
                assertTrue("$lg ${ld.logo}", ld.logo!!.startsWith("$C/i/teamlogos/") && ld.logo!!.endsWith("&w=96&h=96"))
            }
        }
        val nfl = LeadersParse.parse(SportLeague.NFL, fx("leaders_nfl.json"))!!
        assertEquals("$C/i/headshots/nfl/players/full/14880.png&w=96&h=96&scale=crop", nfl[0].leaders[0].face)
        assertEquals("$C/i/teamlogos/nfl/500/min.png&w=96&h=96", nfl[0].leaders[0].logo)
        val mlb = LeadersParse.parse(SportLeague.MLB, fx("leaders_mlb.json"))!!
        assertEquals(listOf("Batting average", "Home runs", "ERA"), mlb.map { it.title })
        assertEquals(".316", mlb[0].leaders[0].value)
        val nhl = LeadersParse.parse(SportLeague.NHL, fx("leaders_nhl.json"))!!
        assertEquals(listOf("Goals", "Points"), nhl.map { it.title })
        val cfb = LeadersParse.parse(SportLeague.CFB, fx("leaders_cfb.json"))!!
        assertEquals("$C/i/teamlogos/ncaa/500/2390.png&w=96&h=96", cfb[0].leaders[0].logo)
    }

    @Test fun leaderFaceIsBuiltFromTheIdWhenThePayloadHasNoHref() {
        // Spencer Arrighetti in the live MLB capture: no headshot object, so the face is built from their id (ESPN 404s
        // it today; the screen then falls back to the Astros logo).
        val raw = fx("leaders_mlb.json")
        assertTrue(raw.contains("\"id\":\"4415012\",\"displayName\":\"Spencer Arrighetti\",\"shortName\":\"S. Arrighetti\"}"))
        assertEquals("$C/i/headshots/mlb/players/full/4415012.png&w=96&h=96&scale=crop", LeadersParse.face(SportLeague.MLB, null, "4415012"))
        assertEquals("$C/i/headshots/college-football/players/full/5121169.png&w=96&h=96&scale=crop", LeadersParse.face(SportLeague.CFB, null, "5121169"))
        assertEquals("$C/i/headshots/rpm/players/full/5829.png&w=96&h=96&scale=crop", LeadersParse.face(SportLeague.F1, null, "5829"))
        // The href wins over the id.
        assertEquals("$C/i/headshots/nba/players/full/1.png&w=96&h=96&scale=crop",
            LeadersParse.face(SportLeague.NBA, "https://a.espncdn.com/i/headshots/nba/players/full/1.png", "999"))
    }

    @Test fun leaderFaceRefusesBadAddressesAndSoccerHasNone() {
        // Only a plain path on the one image host, only a numeric id.
        assertNull(LeadersParse.face(SportLeague.NFL, null, null))
        assertNull(LeadersParse.face(SportLeague.NFL, null, "12/../../x"))
        assertNull(LeadersParse.face(SportLeague.NFL, null, "abc"))
        assertEquals("$C/i/headshots/nfl/players/full/7.png&w=96&h=96&scale=crop",
            LeadersParse.face(SportLeague.NFL, "https://evil.example.com/x.png", "7")) // a foreign href is dropped; the id still builds
        assertNull(LeadersParse.face(SportLeague.NFL, "http://a.espncdn.com/i/x.png", null))
        assertNull(EspnScores.headshot("https://a.espncdn.com/i/x.png?img=/evil"))
        assertNull(EspnScores.headshot("https://a.espncdn.com/combiner/i/x.png"))
        // Premier League: ESPN has no soccer headshots, so nothing is built; the club logo from athlete.team is the picture.
        assertNull(LeadersParse.faceDir(SportLeague.EPL))
        assertNull(LeadersParse.face(SportLeague.EPL, null, "253989"))
        val epl = LeadersParse.parse(SportLeague.EPL, fx("leaders_epl.json"))!!
        epl.flatMap { it.leaders }.forEach { assertNull(it.face); assertTrue(it.logo!!.startsWith("$C/i/teamlogos/soccer/500/")) }
        assertEquals("$C/i/teamlogos/soccer/500/382.png&w=96&h=96", epl[0].leaders[0].logo)
    }

    @Test fun reviewFacesMustBeAHeadshotPathAndNoDoubleSlash() {
        // The resizer reads img= as a path; "//host/x" could be read as another host.
        assertNull(EspnScores.logo("https://a.espncdn.com//evil.example/x.png"))
        assertNull(EspnScores.headshot("https://a.espncdn.com//evil.example/x.png"))
        assertNull(EspnScores.logo("https://a.espncdn.com/i/teamlogos//nfl/500/min.png"))
        assertNull(EspnScores.headshot("https://a.espncdn.com/i/headshots//nfl/players/full/1.png"))
        assertNull(LeadersParse.face(SportLeague.NFL, "https://a.espncdn.com//evil.example/x.png", null))
        // Only a headshot's own shape: no team logos, other folders, names or extensions passed off as faces.
        assertNull(EspnScores.headshot("https://a.espncdn.com/i/teamlogos/nfl/500/min.png"))
        assertNull(EspnScores.headshot("https://a.espncdn.com/i/headshots/nfl/players/full/kirk.png"))
        assertNull(EspnScores.headshot("https://a.espncdn.com/i/headshots/nfl/players/full/14880.jpg"))
        assertNull(EspnScores.headshot("https://a.espncdn.com/i/headshots/NFL/players/full/14880.png"))
        assertNull(EspnScores.headshot("https://a.espncdn.com/i/headshots/nfl/players/full/14880.png/x.png"))
        assertNull(EspnScores.headshot("https://a.espncdn.com/x/i/headshots/nfl/players/full/14880.png"))
        assertNull(EspnScores.headshot(null))
        assertEquals("$C/i/headshots/college-football/players/full/5121169.png&w=96&h=96&scale=crop",
            EspnScores.headshot("https://a.espncdn.com/i/headshots/college-football/players/full/5121169.png"))
        // A bad href falls through to the id, which builds a good path.
        assertEquals("$C/i/headshots/nfl/players/full/14880.png&w=96&h=96&scale=crop",
            LeadersParse.face(SportLeague.NFL, "https://a.espncdn.com//evil.example/x.png", "14880"))
        // Logos still pass as before.
        assertEquals("$C/i/teamlogos/nfl/500/min.png&w=96&h=96", EspnScores.logo("https://a.espncdn.com/i/teamlogos/nfl/500/min.png"))
    }

    @Test fun f1DriversGetFacesConstructorsGetInitials() {
        val f1 = LeadersParse.fromF1(StandingsParse.parse(SportLeague.F1, fx("standings_f1.json"))!!)
        val drivers = f1.first { it.title == "Drivers, points" }.leaders
        val teams = f1.first { it.title == "Constructors, points" }.leaders
        assertEquals("$C/i/headshots/rpm/players/full/5829.png&w=96&h=96&scale=crop", drivers[0].face)
        assertTrue(drivers.all { it.face != null })
        assertTrue(teams.all { it.face == null && it.logo == null })
    }

    /** 1.36: constructors carry `points`, not `championshipPts` (live ESPN standings, curl 2026-12-13). */
    @Test fun f1ConstructorPointsShowOnStandingsAndLeaders() {
        for (fixture in listOf("standings_f1.json", "standings_f1_live_2026-12-13.json")) {
            val groups = StandingsParse.parse(SportLeague.F1, fx(fixture))!!
            val teams = groups.first { it.title == "Constructors" }
            assertEquals("Mercedes", teams.rows[0].name); assertEquals("736", teams.rows[0].cells.single())
            assertEquals("545", teams.rows[1].cells.single())
            assertTrue(fixture, teams.rows.none { it.cells.single() == "-" })
            assertEquals("442", groups.first { it.title == "Drivers" }.rows[0].cells.single())
            val leaders = LeadersParse.fromF1(groups)
            val cons = leaders.first { it.title == "Constructors, points" }.leaders
            assertEquals("736", cons[0].value)
            assertTrue(fixture, cons.none { it.value == "-" })
            assertEquals("442", leaders.first { it.title == "Drivers, points" }.leaders[0].value)
        }
    }

    // ------------------------------------------------------------------ league schedule

    @Test fun leagueScheduleWindowAndMineFirst() {
        val l = SchedJson.fixtures(SportLeague.EPL.path, fx("scoreboard_epl_month.json"))!!
        val sel = LeagueSchedule.select(l, now, mine = { it.home.abbr == "BHA" })
        assertEquals(listOf("401878745", "401878746"), sel.map { it.id }) // finished ones gone, "mine" first
        // Sat 11 PM in Denver is already Sunday in ESPN's Eastern days.
        assertEquals((13..20).map { "202612$it" }, LeagueSchedule.days(now))
        assertEquals(listOf("20261228", "20261229", "20261230", "20261231", "20270101", "20270102", "20270103", "20270104"), LeagueSchedule.days(ms("2026-12-28T12:00:00Z")))
        assertEquals(8, LeagueSchedule.urls(SportLeague.NBA, now).size)
        assertTrue(LeagueSchedule.urls(SportLeague.NBA, now).first().endsWith("/basketball/nba/scoreboard?dates=20261213&limit=200"))
        assertEquals(2, LeagueSchedule.urls(SportLeague.F1, now).size)
        assertTrue(LeagueSchedule.urls(SportLeague.NFL, now).single().endsWith("/football/nfl/scoreboard"))
        // Every URL stays on the pinned host.
        SportLeague.entries.forEach { lg ->
            (LeagueSchedule.urls(lg, now) + listOfNotNull(StandingsParse.url(lg), LeadersParse.url(lg))).forEach { assertTrue(it, EspnHttp.allowed(it)) }
        }
    }

    // ------------------------------------------------------------------ fetch, cache, fail quiet

    @Test fun cachesAnHourThenKeepsLastGoodCopyOnFailure() {
        var t = now; var body: String? = fx("schedule_nfl_den.json"); var calls = 0
        ScheduleData.clock = { t }
        ScheduleData.fetch = { u, _ -> calls++; assertTrue(EspnHttp.allowed(u)); body }
        val den = HouseTeam.of("nfl.den", "Broncos").single()
        val a = ScheduleData.teamSchedule(den)!!
        assertEquals(2, a.value.size); assertFalse(a.failed)
        assertEquals(1, calls)
        t += 30 * 60_000L
        assertEquals(a, ScheduleData.teamSchedule(den)); assertEquals(1, calls) // fresh for an hour
        t += 31 * 60_000L; body = null
        val b = ScheduleData.teamSchedule(den)!!
        assertTrue(b.failed); assertEquals(a.atMs, b.atMs); assertEquals(2, calls) // last good copy, its time kept
        assertTrue(ScheduleData.teamSchedule(den)!!.failed); assertEquals(2, calls) // backing off: no new call
    }

    @Test fun nothingFetchedInTheBackground() {
        var calls = 0
        ScheduleData.fetch = { _, _ -> calls++; null }
        GameData.foreground = false
        try { assertNull(ScheduleData.standings(SportLeague.NFL)); assertEquals(0, calls) } finally { GameData.foreground = true }
    }

    @Test fun footballWithNothingLeftAsksForThePostseason() {
        val urls = ArrayList<String>()
        ScheduleData.clock = { now }
        ScheduleData.fetch = { u, _ -> urls += u; if (u.endsWith("seasontype=3")) fx("schedule_cfb_wis_post.json") else fx("schedule_cfb_wis.json") }
        val l = ScheduleData.teamSchedule(HouseTeam.of("ncaa.wis", "Wisconsin Badgers").first())!!
        assertEquals(3, l.value.size)
        assertEquals(2, urls.size)
        assertTrue(urls[1].endsWith("/football/college-football/teams/275/schedule?seasontype=3"))
    }

    @Test fun cacheIsBounded() {
        ScheduleData.fetch = { _, _ -> fx("schedule_nfl_den.json") }
        for (i in 0 until 80) assertNotNull(ScheduleData.teamSchedule(HouseTeam("nfl.x$i", "football/nfl", "x$i", "X")))
        assertTrue(ScheduleData.cacheSize() <= 60)
    }

    // ------------------------------------------------------------------ review fixes

    @Test fun s1SecondLoadOfAUrlInFlightWaitsForTheFirst() {
        val gate = java.util.concurrent.CountDownLatch(1)
        val entered = java.util.concurrent.CountDownLatch(1)
        var calls = 0
        ScheduleData.clock = { now }
        ScheduleData.fetch = { _, _ -> synchronized(this) { calls++ }; entered.countDown(); gate.await(5, java.util.concurrent.TimeUnit.SECONDS); fx("standings_f1.json") }
        val pool = java.util.concurrent.Executors.newFixedThreadPool(2)
        try {
            // F1 standings and leaders read the same URL at once (the league page's parallel loads).
            val a = pool.submit<Loaded<List<StandGroup>>?> { ScheduleData.standings(SportLeague.F1) }
            assertTrue(entered.await(5, java.util.concurrent.TimeUnit.SECONDS))
            val b = pool.submit<Loaded<Pair<List<LeaderCat>, String?>>?> { ScheduleData.leaders(SportLeague.F1) }
            Thread.sleep(150)
            assertFalse("the second waits, it doesn't come back empty", b.isDone)
            gate.countDown()
            assertNotNull(a.get(5, java.util.concurrent.TimeUnit.SECONDS))
            assertEquals(listOf("Drivers, points", "Constructors, points"), b.get(5, java.util.concurrent.TimeUnit.SECONDS)!!.value.first.map { it.title })
            assertEquals(1, calls)
            // Same URL, another parse (NFL games and NFL season): the body fetched a moment ago is reused.
            var n = 0
            ScheduleData.fetch = { _, _ -> n++; fx("scoreboard_nfl_week.json") }
            assertNotNull(ScheduleData.leagueGames(SportLeague.NFL)); assertNotNull(ScheduleData.season(SportLeague.NFL))
            assertEquals(1, n)
        } finally { pool.shutdownNow() }
    }

    @Test fun s3NoTimeYetStaysUpcomingAndOnComingUpAllItsDay() {
        val f = SchedJson.fixtures("baseball/mlb", fx("scoreboard_mlb_offseason.json"))!!.first() // timeValid false, 05:00Z placeholder
        assertFalse(f.timeKnown)
        assertEquals(LiveLink.Phase.UPCOMING, LiveLink.phase(f, f.startMs + 3 * 3600_000L))
        assertEquals(LiveLink.Phase.UPCOMING, LiveLink.phase(f, f.startMs + 20 * 3600_000L))
        assertEquals(LiveLink.Phase.LIVE, LiveLink.phase(f.copy(state = "in"), f.startMs + 3 * 3600_000L))
        assertEquals(LiveLink.Phase.FINAL, LiveLink.phase(f.copy(state = "post"), f.startMs))
        // Kept through the end of Feb 19 Eastern, gone after.
        assertEquals(ms("2027-02-20T05:00:00Z"), ComingUp.keepUntil(f))
        val t = HouseTeam("mlb.cin", "baseball/mlb", "cin", "Reds")
        assertEquals(1, ComingUp.build(listOf(t to listOf(f)), ms("2027-02-20T04:00:00Z")).size)
        assertEquals(0, ComingUp.build(listOf(t to listOf(f)), ms("2027-02-20T05:01:00Z")).size)
    }

    @Test fun s4LogosGoThroughEspnsResizerOnItsOneHost() {
        assertEquals("https://a.espncdn.com/combiner/i?img=/i/teamlogos/nfl/500/nyj.png&w=96&h=96", EspnScores.logo("https://a.espncdn.com/i/teamlogos/nfl/500/nyj.png"))
        assertEquals("https://a.espncdn.com/combiner/i?img=/guid/2876e98b-b9bc/logos/primary_logo_on_black_color.png&w=96&h=96",
            EspnScores.logo("https://a.espncdn.com/guid/2876e98b-b9bc/logos/primary_logo_on_black_color.png"))
        assertNull(EspnScores.logo("https://a.espncdn.com/i/x.png?img=/evil"))
        assertNull(EspnScores.logo("https://a.espncdn.com/i/../../x.png"))
        assertNull(EspnScores.logo("https://a.espncdn.com/i/x.svg"))
        assertNull(EspnScores.logo("https://b.espncdn.com/i/x.png")) // N6: one host only
        assertNull(EspnScores.logo("http://a.espncdn.com/i/x.png"))
        assertNull(EspnScores.logo(null))
        // The parsers hand out resized logos (the Jets' was 4096 px).
        val f = SchedJson.fixtures("football/nfl", fx("schedule_nfl_den.json"))!!.first()
        assertTrue(f.away.logo!!, f.away.logo!!.startsWith("https://a.espncdn.com/combiner/i?img=/") && f.away.logo!!.endsWith("&w=96&h=96"))
    }

    @Test fun n5LeadersSeasonOnlyWhenNotTheCurrentOne() {
        assertNull(LeadersParse.seasonName("""{"requestedSeason":{"displayName":"2026-27"},"currentSeason":{"displayName":"2026-27"}}"""))
        assertEquals("2026", LeadersParse.seasonName("""{"requestedSeason":{"displayName":"2026"},"currentSeason":{"displayName":"2027"}}"""))
    }

    @Test fun n8PostseasonAskedForEveryLeague() {
        val urls = ArrayList<String>()
        ScheduleData.clock = { ms("2027-04-20T06:00:00Z") } // after the Nuggets' regular season
        ScheduleData.fetch = { u, _ -> urls += u; fx("schedule_nba_den.json") }
        ScheduleData.teamSchedule(HouseTeam.of("nba.den", "Nuggets").single())
        assertTrue(urls.last().endsWith("/basketball/nba/teams/den/schedule?seasontype=3"))
    }

    @Test fun mlbLeadersShowTheNumberNotEspnsStatLine() {
        assertEquals(".316", LeadersParse.shown("avg", "179-567, 42 HR, 3B, 34 2B", 0.3156965970993042))
        assertEquals("45", LeadersParse.shown("homeRuns", "135-581, 45 HR, 3B", 45.0))
        assertEquals("1.80", LeadersParse.shown("ERA", "174.2 IP, 35 ER, 96 H", 1.8034000396728516))
        assertEquals("35.9", LeadersParse.shown("pointsPerGame", "35.9", 35.857))
        assertEquals("3970", LeadersParse.shown("passingYards", "3970", 3970.0))
    }
}
