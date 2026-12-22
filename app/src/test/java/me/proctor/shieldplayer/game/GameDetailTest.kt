package me.proctor.shieldplayer.game

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

/**
 * 1.41: scores on the football league pages, the game page and its highlights. Fixtures in test/resources/gamepage are
 * made up (teams, players, ids and clip paths invented) in the shape of ESPN's public summary and scoreboard as
 * captured on 2026-12-20; nothing real.
 */
class GameDetailTest {
    private fun fx(n: String) = javaClass.getResource("/gamepage/$n")!!.readText()
    private fun ms(iso: String) = Instant.parse(iso).toEpochMilli()
    /** Sun 2026-12-20, 2:30 PM in Denver. */
    private val now = ms("2026-12-20T21:30:00Z")

    @After fun tidy() = ScheduleData.reset()

    // ------------------------------------------------------------------ the game page

    @Test fun finalInOvertimeParsesScoreStatusWinnerStatsLeadersAndScoring() {
        val d = GameDetailParse.parse(fx("summary_final_ot.json"), now)!!
        assertTrue(d.final)
        assertEquals("Final/OT", d.status)
        assertEquals("FOX", d.away.abbr); assertEquals("Foxes", d.away.name); assertEquals("13", d.away.score); assertTrue(d.away.winner)
        assertEquals("OWL", d.home.abbr); assertFalse(d.home.winner)
        assertEquals("7-7", d.away.record)
        assertEquals(listOf("7", "0", "0", "3", "3"), d.away.line)
        assertEquals(listOf("Total yards", "Passing", "Rushing", "Turnovers", "3rd down", "Time of possession", "Penalties"), d.stats.map { it.label })
        assertEquals(DetailStat("Time of possession", "33:12", "29:48"), d.stats[5])
        assertEquals(DetailStat("Penalties", "5-40", "7-55"), d.stats[6])
        assertEquals(listOf("Passing", "Rushing", "Receiving"), d.awayLeaders.map { it.category }) // sacks are left out
        assertEquals(DetailLeader("Passing", "Q. Dawson", "22/31, 244 YDS, 2 TD"), d.awayLeaders[0])
        assertEquals("E. Finch", d.homeLeaders[2].name)
        assertEquals(5, d.scoring.size)
        assertEquals("FOX", d.scoring[2].team) // named by team id only
        assertEquals(listOf("1st quarter", "2nd quarter", "4th quarter", "Overtime"), GameDetailParse.byQuarter(d.scoring).map { it.first })
        assertNull(d.downDistance); assertNull(d.possession)
        assertEquals(listOf("1", "2", "3", "4", "OT", "T"), GameDetailParse.lineHeads(5))
    }

    @Test fun clipsKeepOnlyLiveTvClipsOnEspnsTwoHosts() {
        val d = GameDetailParse.parse(fx("summary_final_ot.json"), now)!!
        // Six listed: one expired, one phone-only, one with an http playlist and an MP4 on another host.
        assertEquals(listOf("70000000", "70000001", "70000002"), d.clips.map { it.id })
        val c = d.clips[0]
        assertEquals("https://cmp-espn.media.dssott.com/opp/hls/espn/wsc/2026/1219/test-clip-0/test-clip-0/playlist.m3u8", c.url)
        assertTrue(c.mp4!!.startsWith("https://espnmedia-cdn.akamaized.net/"))
        assertEquals(18, c.seconds)
        // Past the expiry every clip goes.
        assertTrue(GameDetailParse.parse(fx("summary_final_ot.json"), ms("2037-01-01T00:00:00Z"))!!.clips.isEmpty())
    }

    @Test fun clipUrlRefusesAnythingButHttpsOnTheTwoHosts() {
        assertTrue(GameDetailParse.clipUrl("https://cmp-espn.media.dssott.com/opp/hls/espn/a/seg-1.ts"))
        assertTrue(GameDetailParse.clipUrl("https://espnmedia-cdn.akamaized.net/espn/media/a.mp4"))
        assertFalse(GameDetailParse.clipUrl("http://cmp-espn.media.dssott.com/opp/a.m3u8"))
        assertFalse(GameDetailParse.clipUrl("https://evil.example.com/a.m3u8"))
        assertFalse(GameDetailParse.clipUrl("https://cmp-espn.media.dssott.com.evil.example/a.m3u8"))
        assertFalse(GameDetailParse.clipUrl("https://user@cmp-espn.media.dssott.com/a.m3u8"))
        assertFalse(GameDetailParse.clipUrl("https://cmp-espn.media.dssott.com:8443/a.m3u8"))
        assertFalse(GameDetailParse.clipUrl("https://cmp-espn.media.dssott.com/a/../b.m3u8"))
        assertFalse(GameDetailParse.clipUrl("https://watch.auth.api.espn.com/video/auth/brightcove/x/asset"))
        assertFalse(GameDetailParse.clipUrl(null))
    }

    @Test fun liveGameHasClockStatusAndSituation() {
        val d = GameDetailParse.parse(fx("summary_live.json"), now)!!
        assertTrue(d.live)
        assertEquals("Q3 4:12", d.status)
        assertEquals("2nd & 7 at RAM 40", d.downDistance)
        assertEquals("RAM", d.possession)
        assertEquals("T. Vale up the middle to RAM 40 for 3 yards.", d.lastPlay)
        assertFalse(d.away.winner || d.home.winner)
        assertTrue(d.clips.isEmpty())
    }

    @Test fun statusWords() {
        assertEquals("Final", GameDetailParse.status("post", "Final", null, null))
        assertEquals("Final/OT", GameDetailParse.status("post", "Final/OT", null, null))
        assertEquals("Final/2OT", GameDetailParse.status("post", "Final/2OT", null, null))
        assertEquals("Postponed", GameDetailParse.status("post", "Postponed", null, null))
        assertEquals("Final", GameDetailParse.status("post", null, null, null))
        assertEquals("Q2 0:41", GameDetailParse.status("in", "0:41 - 2nd", 2, "0:41"))
        assertEquals("OT 1:20", GameDetailParse.status("in", "1:20 - OT", 5, "1:20"))
        assertEquals("Halftime", GameDetailParse.status("in", "Halftime", 2, "0:00"))
        assertEquals("End of 3rd", GameDetailParse.status("in", "End of 3rd", 3, "0:00"))
    }

    @Test fun brokenOrHostileAnswersGiveNothing() {
        assertNull(GameDetailParse.parse(null, now))
        assertNull(GameDetailParse.parse("{}", now))
        assertNull(GameDetailParse.parse("[" .repeat(100), now))
        // A header with no competitors.
        assertNull(GameDetailParse.parse("""{"header":{"competitions":[{"competitors":[]}]}}""", now))
    }

    @Test fun oneBigHighlightFirst() {
        val d = GameDetailParse.parse(fx("summary_final_ot.json"), now)!!
        assertEquals(2026, d.season); assertEquals(2, d.seasonType); assertEquals(15, d.week)
        // ESPN's recap (its headline says Game Highlights) is the big tile; the short clips are "More clips".
        val p = HighlightPlan.plan(d, LiveLink.Phase.FINAL)
        assertEquals(HighlightPlan.Big.RECAP, p.big)
        assertEquals("Foxes vs. Owls: Game Highlights", p.recap!!.headline)
        assertEquals(listOf("70000000", "70000001"), p.more.map { it.id })
        assertEquals("More clips (2)", p.moreTitle)
        // No recap among the clips: the full game on YouTube, every clip under it.
        val noRecap = d.copy(clips = d.clips.filter { it.id != "70000002" })
        val y = HighlightPlan.plan(noRecap, LiveLink.Phase.FINAL)
        assertEquals(HighlightPlan.Big.YOUTUBE, y.big); assertEquals(2, y.more.size)
        assertEquals(HighlightPlan.Big.YOUTUBE, HighlightPlan.plan(null, LiveLink.Phase.FINAL).big)
        // Live: no recap and no YouTube (Watch is the action); the clips are in-progress clips.
        val live = GameDetailParse.parse(fx("summary_live.json"), now)!!
        assertEquals(HighlightPlan.Big.NONE, HighlightPlan.plan(live, LiveLink.Phase.LIVE).big)
        val liveClips = HighlightPlan.plan(live.copy(clips = noRecap.clips), LiveLink.Phase.LIVE)
        assertEquals(HighlightPlan.Big.NONE, liveClips.big); assertEquals("In-progress clips (2)", liveClips.moreTitle)
        assertEquals(HighlightPlan.Big.NONE, HighlightPlan.plan(null, LiveLink.Phase.UPCOMING).big)
    }

    @Test fun fullGameYoutubeWords() {
        assertEquals("Dolphins vs Packers Game Highlights Week 15 2026", HighlightSearch.fullGame("Dolphins", "Packers", true, 2026, 2, 15))
        assertEquals("Dolphins vs Packers Game Highlights 2026", HighlightSearch.fullGame("Dolphins", "Packers", true, 2026, 3, 2)) // playoffs: no week
        assertEquals("Badgers vs Hawkeyes Game Highlights College Football", HighlightSearch.fullGame("Badgers", "Hawkeyes", false, null, null, null))
    }

    @Test fun fullVideoMayNotBeUpYet() {
        val start = ms("2026-12-20T18:00:00Z")
        assertTrue(HighlightSearch.maybeNotPosted(start, start + 5 * 3600_000L)) // ended about 1.5 h ago
        assertFalse(HighlightSearch.maybeNotPosted(start, start + 8 * 3600_000L)) // ended 4.5 h ago
        assertFalse(HighlightSearch.maybeNotPosted(start, start + 6 * 3600_000L)) // ended 2.5 h ago (1.42)
        assertTrue(HighlightSearch.maybeNotPosted(start, start + 7 * 3600_000L, endMs = start + 6 * 3600_000L)) // ESPN's end time wins
    }

    @Test fun youtubeSearchWords() {
        val q = HighlightSearch.query("Harbor City Foxes", "Pine Valley Owls", ms("2026-12-20T01:15:00Z"))
        // 6:15 PM Saturday in Denver is 8:15 PM Eastern, still Dec 19 there.
        assertEquals("Harbor City Foxes vs Pine Valley Owls highlights Dec 19 2026", q)
        assertEquals("https://www.youtube.com/results?search_query=Harbor+City+Foxes+vs+Pine+Valley+Owls+highlights+Dec+19+2026", HighlightSearch.webUrl(q))
    }

    @Test fun clipKeys() {
        assertEquals(ClipKeys.Action.TOGGLE, ClipKeys.action("Center"))
        assertEquals(ClipKeys.Action.BACK_10, ClipKeys.action("Left"))
        assertEquals(ClipKeys.Action.AHEAD_10, ClipKeys.action("Right"))
        assertEquals(ClipKeys.Action.NEXT, ClipKeys.action("Down"))
        assertEquals(ClipKeys.Action.PREVIOUS, ClipKeys.action("Up"))
        assertEquals(ClipKeys.Action.CLOSE, ClipKeys.action("Back"))
        assertEquals(ClipKeys.Action.SHOW, ClipKeys.action("Other"))
    }

    // ------------------------------------------------------------------ the league page's scores

    private fun week() = SchedJson.fixtures(SportLeague.NFL.path, fx("scoreboard_week.json"))!!

    @Test fun scheduleCarriesScoresAndStatusWords() {
        val l = week()
        val ot = l.first { it.away.abbr == "FOX" }
        assertEquals("13", ot.awayScore); assertEquals("10", ot.homeScore); assertEquals("Final/OT", ot.detail)
        assertNull(l.first { it.state == "pre" }.awayScore) // no 0-0 before kickoff
    }

    @Test fun finalRowsShowTheScoreTheWinnerAndFinal() {
        val l = week()
        val ot = l.first { it.away.abbr == "FOX" }
        val s = LiveLink.rowScore(ot, LiveLink.Phase.FINAL, null)!!
        assertEquals(LiveLink.RowScore("13", "10", true, false, "Final/OT"), s)
        val home = l.first { it.away.abbr == "BEE" }
        assertEquals(LiveLink.RowScore("17", "24", false, true, "Final"), LiveLink.rowScore(home, LiveLink.Phase.FINAL, null))
        // The minute's board wins over the hourly schedule.
        val board = EspnScores.parseScoreboard(League.NFL, fx("scoreboard_week.json"))!!
        val liveFx = l.first { it.state == "in" }
        val b = board.first { it.id == liveFx.id }
        assertEquals(LiveLink.RowScore("10", "10", false, false, "Q3 4:12"), LiveLink.rowScore(liveFx, LiveLink.Phase.LIVE, b))
        // Live with no board copy: nothing (the row says "Live now").
        assertNull(LiveLink.rowScore(liveFx, LiveLink.Phase.LIVE, null))
        assertNull(LiveLink.rowScore(l.first { it.state == "pre" }, LiveLink.Phase.UPCOMING, null))
    }

    @Test fun weekListKeepsFinalsAndOrdersMineLiveUpcomingFinal() {
        val l = week()
        val phase = { f: Fixture -> LiveLink.phase(f, now) }
        val mine = { f: Fixture -> f.home.abbr == "OAK" || f.away.abbr == "OAK" }
        val order = LeagueSchedule.selectWeek(l, now, mine, phase).map { it.away.abbr }
        // Mine (a final) first, then live, then upcoming, then the other final.
        assertEquals(listOf("BEE", "ELK", "GUL", "FOX"), order)
        assertEquals(listOf("Your teams", "Live now", "This week", "Final"),
            LeagueSchedule.selectWeek(l, now, mine, phase).map { LeagueSchedule.weekHead(mine(it), phase(it)) })
        // Finals latest first.
        val two = LeagueSchedule.selectWeek(l, now, { false }, phase).filter { phase(it) == LiveLink.Phase.FINAL }.map { it.away.abbr }
        assertEquals(listOf("BEE", "FOX"), two)
        // The old list (other leagues) still drops finished games.
        assertTrue(LeagueSchedule.select(l, now, mine).none { it.state == "post" })
        assertTrue(LeagueSchedule.keepsFinals(SportLeague.NFL) && LeagueSchedule.keepsFinals(SportLeague.CFB) && !LeagueSchedule.keepsFinals(SportLeague.NBA))
    }

    @Test fun clipRedirectsStayOnTheTwoHosts() {
        val from = "https://cmp-espn.media.dssott.com/opp/hls/a/playlist.m3u8"
        assertEquals("https://cmp-espn.media.dssott.com/opp/hls/a/index-f1.m3u8", me.proctor.shieldplayer.ClipDataSource.hop(from, "index-f1.m3u8"))
        assertEquals("https://espnmedia-cdn.akamaized.net/x/a.mp4", me.proctor.shieldplayer.ClipDataSource.hop(from, "https://espnmedia-cdn.akamaized.net/x/a.mp4"))
        assertNull(me.proctor.shieldplayer.ClipDataSource.hop(from, "https://evil.example.com/a.ts"))
        assertNull(me.proctor.shieldplayer.ClipDataSource.hop(from, "http://cmp-espn.media.dssott.com/a.ts"))
        assertNull(me.proctor.shieldplayer.ClipDataSource.hop(from, null))
    }

    // ------------------------------------------------------------------ the fetch

    @Test fun gameDetailFetchesTheSummaryOnceAndCachesALiveGameBriefly() {
        var t = now
        ScheduleData.clock = { t }
        val asked = ArrayList<String>()
        ScheduleData.fetch = { u, _ -> asked += u; fx("summary_live.json") }
        val f = week().first { it.state == "in" }
        val a = ScheduleData.gameDetail(f, live = true)
        assertNotNull(a); assertEquals(listOf("https://site.api.espn.com/apis/site/v2/sports/football/nfl/summary?event=${f.id}"), asked)
        ScheduleData.gameDetail(f, live = true); assertEquals(1, asked.size)
        t += 61_000 // past the live age and the shared body's minute
        ScheduleData.gameDetail(f, live = true); assertEquals(2, asked.size)
        // A league the summary isn't read for.
        assertNull(ScheduleData.gameDetail(f.copy(path = "soccer/eng.1"), live = false))
    }
}
