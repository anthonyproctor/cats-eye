package me.proctor.shieldplayer.game

import me.proctor.shieldplayer.Channel
import me.proctor.shieldplayer.SportsCard
import me.proctor.shieldplayer.SportsDetect
import me.proctor.shieldplayer.SportsItem
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 1.49 Other games: held scores, RedZone and NFL Network, the other sports on now, and the order. Made-up channels. */
class OtherGamesTest {
    private val t0 = java.time.Instant.parse("2026-12-27T19:30:00Z").toEpochMilli()
    private val start = t0 / 1000 - 1800
    private var now = t0
    @After fun done() { GameData.reset(); ExtraScores.reset() }

    private fun ev(id: Int, a: String, h: String, sa: Int = 0, sh: Int = 0, state: String = "in", detail: String = "5:00 - 2nd", an: String = a, hn: String = h) =
        """{"id":"$id","date":"2026-12-27T19:00Z","status":{"type":{"state":"$state","shortDetail":"$detail"},"displayClock":"5:00","period":2},"competitions":[{"competitors":[{"homeAway":"home","score":"$sh","team":{"id":"1$id","abbreviation":"$h","displayName":"$hn","shortDisplayName":"$hn","location":"$hn"}},{"homeAway":"away","score":"$sa","team":{"id":"2$id","abbreviation":"$a","displayName":"$an","shortDisplayName":"$an","location":"$an"}}]}]}"""
    private fun events(vararg e: String) = """{"events":[${e.joinToString(",")}]}"""

    /** An item exactly as Sports Now files it. */
    private fun item(ch: String, title: String, section: String = "US| ESPN+", epg: String? = null): SportsItem? =
        SportsDetect.classify(section, title, epg, ch)?.let { (tag, e) -> SportsItem(Channel(ch, ch, section, null), tag, title, start, start + 3 * 3600, e, false, section) }
    private fun cards(vararg i: SportsItem?) = i.filterNotNull().map { SportsCard(null, listOf(it)) }
    private fun stops(c: List<SportsCard>, here: String? = null, watching: String? = null, loaded: (League) -> Boolean = { true }, wait: Boolean = false, stillOn: (Fixture, Channel) -> Boolean = { _, _ -> false }, board: (ExtraBoard) -> List<BoardGame>? = { null }) =
        OtherEvents.stops(c, { it.best.channel }, t0, here, watching, loaded, board, { wait }, stillOn)

    @Test fun aScoreFromWhenTheChannelWasFirstTunedIsNeverShownAsCurrent() {
        GameData.clock = { now }; GameData.fetch = { _, _ -> events(ev(1, "NE", "NYJ", 0, 0)) }
        val g = GameData.scoreboard(League.NFL)!!.single(); val stop = GameStop(g, Channel("a", "A", "c", null), setOf("a"), false)
        now += 3600_000; GameData.fetch = { _, _ -> events(ev(1, "NE", "NYJ", 10, 14)) }; GameData.scoreboard(League.NFL)
        assertEquals("the old rule handed back the hour-old score", "0", GameData.delayed("1", 30_000)!!.home.score)
        assertNull(GameZap.shownScore(stop, 30_000))
        now += 29_000; assertNull(GameZap.shownScore(stop, 30_000))
        assertEquals(now + 1_000, GameZap.nextScoreAt(stop, 30_000))
        now += 1_000; assertEquals(ShownScore("NE 10 at NYJ 14", "Q2"), GameZap.shownScore(stop, 30_000))
        assertNull("a channel set 60 s behind waits longer", GameZap.shownScore(stop, 60_000))
        now += 4 * 60_000; assertNull("ESPN gone quiet: no claim", GameZap.shownScore(stop, 30_000))
    }

    @Test fun theOrderNeverHintsAtAScoreNotShownYet() {
        fun s(id: Int, a: Int, h: Int, period: Int) = GameStop(EspnScores.parseScoreboard(League.NFL, events(ev(id, "A$id", "H$id", a, h)))!!.single().copy(period = period, clock = "1:00"), Channel("c$id", "c$id", "c", null), setOf("c$id"), false)
        val l = listOf(s(1, 30, 0, 1), s(2, 7, 7, 5), s(3, 0, 3, 4)) // game 2 is in overtime, and nothing may be shown yet
        assertEquals(listOf(1, 2, 3).map { "nfl:$it" }, GameZap.order(l, emptyList(), emptySet(), { GameZap.hideScore(it.game!!) }).map { it.key })
    }

    @Test fun redZoneAndNflNetworkByName() {
        val rz = NflChannels.Kind.REDZONE; val net = NflChannels.Kind.NETWORK
        for (n in listOf("NFL RED ZONE", "US: NFL RedZone HD", "NFL REDZONEHD", "NFL Red-Zone FHD", "RedZone", "USA | NFL REDZONE ᴴᴰ")) assertEquals(n, rz, NflChannels.kind(n))
        for (n in listOf("NFL NETWORK HD", "US: NFL Network", "NFL NETWORK ᶠᴴᴰ", "NFLN", "NFL NET", "NFLNETWORKHD")) assertEquals(n, net, NflChannels.kind(n))
        for (n in listOf("NFL DENVER BRONCOS", "COLLEGE RED ZONE", "NHL NETWORK", "MLB NETWORK", "NBC NETWORK", "NFL NETFLIX GAMES", "DREDZONE")) assertNull(n, NflChannels.kind(n))
    }

    @Test fun redZoneOnlyWhileItIsOn() {
        fun f(id: String, t: String?) = NflChannels.Feed(Channel(id, "NFL RED ZONE", "c", null), t)
        fun on(live: Int, vararg f: NflChannels.Feed) = NflChannels.on(NflChannels.Kind.REDZONE, f.toList(), live, t0).map { it.channel.streamId }
        assertEquals(emptyList<String>(), on(0, f("a", "NFL RedZone")))
        assertEquals(listOf("a", "b"), on(1, f("a", "NFL RedZone"), f("b", null), f("c", "Off Air")))
        assertEquals(emptyList<String>(), on(5, f("a", "NFL RedZone returns Sunday"), f("b", null)))
        assertEquals(emptyList<String>(), on(5, f("a", "Paid Programming")))
        assertEquals("no guide: only with games side by side", emptyList<String>(), on(1, f("a", null)))
        assertEquals(listOf("a"), on(2, f("a", null)))
        assertEquals(1, NflChannels.on(NflChannels.Kind.NETWORK, listOf(f("n", "NFL GameDay Live")), 1, t0).size)
        assertEquals(0, NflChannels.on(NflChannels.Kind.NETWORK, listOf(f("n", "NFL GameDay Live")), 0, t0).size)
    }

    @Test fun otherSportsAreRealEventsOnly() {
        val real = cards(item("E1", "Premier League: Arsenal v Crystal Palace"), item("E2", "ATP Tennis: Sinner vs. Alcaraz"), item("E3", "UFC 399", "US| PPV"),
            item("E4", "College Basketball ᴸᶦᵛᵉ"), item("E5", "Six Nations Rugby: Ireland v France"))
        assertEquals(setOf("Arsenal v Crystal Palace", "Sinner vs. Alcaraz", "UFC 399", "College Basketball", "Ireland v France"), stops(real).map { it.name }.toSet())
        assertEquals("Tennis", stops(real).first { "Sinner" in it.name }.label)
        val no = cards(item("N1", "SportsCenter"), item("N2", "Premier League Review: Arsenal v Chelsea"), item("N3", "2019 World Series: Astros at Nationals"), item("N4", "College Basketball"),
            item("N5", "Classic Boxing: Ali vs. Frazier"), item("N6", "The Pat Show Podcast"), item("N7", "NFL RedZone", epg = "Sports event"), item("N8", "Wimbledon Replay: Sinner v Alcaraz"),
            item("N9", "NBA Basketball: Nuggets at Lakers"), item("N10", "Off Air"), item("NFL NETWORK HD", "NFL Football: Broncos at Chiefs"), item("REPLAY 24/7", "Arsenal v Chelsea"))
        assertEquals(emptyList<String>(), stops(no).map { it.name })
        // ESPN not read yet: a pro game is offered with no score rather than called a replay.
        assertEquals(listOf("Nuggets at Lakers"), stops(cards(item("N9", "NBA Basketball: Nuggets at Lakers")), loaded = { false }).map { it.name })
    }

    @Test fun dozensOfEventChannelsNeverFillTheRow() {
        val flood = (1..60).map { item("ESPN+ $it", "ATP Tennis: Player$it vs. Rival$it") } + (1..30).map { item("PPV $it", "Boxing: Red$it vs. Blue$it") } + (1..30).map { item("R $it", "Rugby: Reds$it v Blues$it") }
        val all = stops(cards(*flood.toTypedArray()), here = "ESPN+ 60")
        assertTrue("${all.size} cards", all.size <= 11) // 10, and the one on now
        assertEquals(setOf("Tennis", "Boxing", "Rugby"), all.map { it.label }.toSet())
        assertTrue("the one on now is never left out", all.any { it.channel.streamId == "ESPN+ 60" })
        // One event on two channels is one card.
        assertEquals(1, stops(cards(item("X1", "ATP Tennis: Sinner vs. Alcaraz"), item("X2", "ATP Tennis: Sinner vs. Alcaraz", "US| TENNIS"))).size)
    }

    @Test fun soccerAndCollegeBasketballGetRealScoresHeldBack() {
        ExtraScores.clock = { now }; GameData.clock = { now }; var home = 0; val asked = ArrayList<String>()
        answer { u -> asked += u
            if ("soccer" in u) events(ev(1, "ARS", "CRY", 0, home, detail = "11'", an = "Arsenal", hn = "Crystal Palace"), ev(2, "MUN", "CHE", 1, 1, "post", "FT", "Manchester United", "Chelsea"))
            else events(ev(3, "OSU", "MSU", 40, 38, an = "Ohio State", hn = "Michigan State"), ev(4, "OHIO", "MICH", 1, 2, an = "Ohio", hn = "Michigan")) }
        val c = cards(item("S1", "Premier League: Arsenal v Crystal Palace"), item("S2", "Premier League: Man Utd v Chelsea"), item("S3", "Premier League: Manchester Utd v Chelsea"),
            item("B1", "College Basketball: Ohio State at Michigan State", "US| BIG TEN"), item("W1", "Women's College Basketball: Ohio at Michigan", "US| BIG TEN"))
        fun get(): List<GameStop> { OtherEvents.wants(c, now) { true }.forEach(ExtraScores::refresh); return stops(c, board = ExtraScores::peek) }
        val s = get()
        assertNull("Manchester United at Chelsea is over: a replay", s.firstOrNull { "Utd v Chelsea" in it.name && it.channel.streamId == "S3" })
        val ars = s.single { it.channel.streamId == "S1" }; val osu = s.single { it.channel.streamId == "B1" }
        assertEquals("soccer/all:1", ars.fixture!!.key); assertEquals("the longer names win", "3", osu.fixture!!.id); assertEquals("NCAAM", osu.label); assertEquals("basketball", osu.sport)
        assertNull("the women's game never gets the men's score", s.single { it.channel.streamId == "W1" }.fixture)
        assertNull(GameZap.shownScore(ars, 30_000)); assertEquals("ARS at CRY", ars.name)
        now += 30_000; assertEquals(ShownScore("ARS 0 at CRY 0", "11'"), GameZap.shownScore(ars, 30_000)); assertEquals("2nd half", GameZap.shownScore(osu, 30_000)!!.period)
        get(); assertEquals("one read a minute per board", 2, asked.size)
        home = 1; now += 31_000; get(); assertEquals("ARS 0 at CRY 0", GameZap.shownScore(ars, 30_000)!!.line)
        now += 30_000; assertEquals("ARS 0 at CRY 1", GameZap.shownScore(ars, 30_000)!!.line)
        // Nothing asked with nothing to look up, or in the background.
        asked.clear(); assertTrue(OtherEvents.wants(cards(item("E2", "ATP Tennis: Sinner vs. Alcaraz")), now) { true }.isEmpty()); GameData.foreground = false; now += 120_000; get(); assertEquals(emptyList<String>(), asked)
    }

    @Test fun theScoreHistoryIsBounded() {
        ExtraScores.clock = { now }; answer { events(*(1..380).map { ev(it, "A$it", "H$it") }.toTypedArray()) }
        ExtraScores.refresh(ExtraBoard.SOCCER); assertEquals(ExtraScores.MAX_GAMES, ExtraScores.games())
    }

    private fun answer(body: (String) -> String) { ExtraScores.fetch = { u, parse -> parse(body(u).reader()) } }

    // ------------------------------------------------------------------ review of ca0de08

    @Test fun everyLiveGameHasAScoreWithEveryLeagueOn() {
        GameData.clock = { now }
        fun run(sizes: Map<League, Int>, live: Int): List<String> {
            GameData.reset(); GameData.clock = { now }
            var n = 0; val boards = sizes.mapValues { (_, size) -> events(*(1..size).map { n++; ev(n, "A$n", "H$n", 3, 7, if (it <= live) "in" else if (it % 2 == 0) "post" else "pre") }.toTypedArray()) }
            GameData.fetch = { u, _ -> boards[League.entries.first { "/${it.path}/" in u }] }
            val dark = ArrayList<String>()
            repeat(6) { m ->
                val games = GameData.allToday(); now += 31_000
                if (m > 0) dark += games.filter { it.live && GameZap.shownScore(GameStop(it, Channel("c", "c", "c", null), emptySet(), false), 30_000) == null }.map { "minute $m ${it.league}:${it.id}" }
                assertTrue(GameData.cacheSizes().third <= GameData.HISTORY_GAMES); now += 30_000
            }
            return dark
        }
        assertEquals("a December Sunday, everything on", emptyList<String>(), run(mapOf(League.NFL to 16, League.NBA to 12, League.NHL to 7, League.MLB to 16, League.NCAAF to 51), 99).take(5))
        assertEquals("a full Saturday, over the bound", emptyList<String>(), run(mapOf(League.NFL to 16, League.NBA to 15, League.NHL to 16, League.MLB to 16, League.NCAAF to 97), 24).take(5))
    }

    @Test fun anOversizedBoardIsReadGameByGame() {
        ExtraScores.clock = { now }; val pad = ",\"links\":\"${"x\\\"}{][".repeat(3_000)}\"}"
        val body = events(*(1..402).map { ev(it, "A$it", "H$it", an = "Away$it", hn = "Home$it").dropLast(1) + pad }.toTypedArray()).replaceFirst("{", "{\"leagues\":[{\"events\":[{\"id\":\"9\"}]}],")
        assertTrue("${body.length}", body.length > 7_000_000); answer { body }
        ExtraScores.refresh(ExtraBoard.SOCCER)
        val g = ExtraScores.peek(ExtraBoard.SOCCER)!!; assertEquals(402, g.size); assertNull(g.last().f.home.logo); assertEquals("402", g.last().f.id)
        // Cut short is no answer, and the last good one stands.
        now += 61_000; answer { body.take(5_000_000) }; ExtraScores.refresh(ExtraBoard.SOCCER); assertEquals(402, ExtraScores.peek(ExtraBoard.SOCCER)!!.size)
        assertTrue("room for today's biggest answers", ExtraScores.CAP >= 2 * 3_416_090 && ExtraScores.MAX_EVENTS > 402)
    }

    @Test fun aSlowDownloadNeverShowsAScoreEarly() {
        ExtraScores.clock = { now }
        answer { now += 25_000; events(ev(1, "ARS", "CRY", 0, 1, an = "Arsenal", hn = "Crystal Palace")) }
        ExtraScores.refresh(ExtraBoard.SOCCER); val key = ExtraScores.peek(ExtraBoard.SOCCER)!!.single().f.key
        now += 29_000; assertNull("29 s after it arrived", ExtraScores.fresh(key, 30_000))
        now += 1_000; assertEquals("1", ExtraScores.fresh(key, 30_000)!!.homeScore)
    }

    @Test fun aGameThatEndedStaysUntilThePictureGetsThere() {
        GameData.clock = { now }; ExtraScores.clock = { now }; var st = "in"
        GameData.fetch = { _, _ -> events(ev(1, "NE", "NYJ", 10, 14, st)) }; answer { events(ev(2, "ARS", "CRY", 0, 1, st, an = "Arsenal", hn = "Crystal Palace")) }
        val soc = cards(item("S1", "Premier League: Arsenal v Crystal Palace"))
        fun ring(here: String? = null): List<String> {
            val g = GameData.allToday(listOf(League.NFL)).single(); ExtraScores.refresh(ExtraBoard.SOCCER)
            val card = SportsCard(g, listOf(SportsItem(Channel("c1", "c1", "c", null), me.proctor.shieldplayer.SportTag.NFL, "", 0, 0, true, false, null)))
            return GameZap.ring(listOf(card), { it.best.channel }, keep = { GameData.stillOn(it.game!!.id, 30_000) || here == "c1" }, others = stops(soc, here, stillOn = { f, _ -> ExtraScores.stillOn(f.key, 30_000) }, board = ExtraScores::peek)).map { it.channel.streamId }
        }
        assertEquals(listOf("c1", "S1"), ring()); now += 61_000; assertEquals(listOf("c1", "S1"), ring())
        st = "post"; now += 61_000; assertEquals("ESPN says final, the TV is 30 s behind", listOf("c1", "S1"), ring())
        now += 29_000; assertEquals(listOf("c1", "S1"), ring())
        now += 2_000; assertEquals("now it's over here too", emptyList<String>(), ring())
        st = "in"; now += 61_000; ring(); st = "post"; now += 3600_000; assertEquals("live an hour ago is no reason to stay", emptyList<String>(), ring())
        now += 31_000; assertEquals("the one they're on stays", listOf("c1"), ring("c1")); assertEquals(listOf("S1"), ring("S1"))
        assertEquals("Final", GameZap.shownScore(stops(soc, "S1", board = ExtraScores::peek).single(), 30_000)!!.period)
    }

    @Test fun aWomensFeedNeverJoinsTheMensCard() {
        val b = listOf(BoardGame(SchedJson.fixtures(ExtraBoard.COLLEGE_BASKETBALL.path, events(ev(3, "OSU", "MSU", 40, 38, an = "Ohio State", hn = "Michigan State")))!!.single()))
        val s = stops(cards(item("W", "College Basketball: Ohio State at Michigan State", "US| NCAA WOMENS BASKETBALL"), item("M", "College Basketball: Ohio State at Michigan State", "US| BIG TEN")), board = { b })
        assertEquals(setOf("W" to null, "M" to "3"), s.map { it.channel.streamId to it.fixture?.id }.toSet()); assertEquals(2, s.map { it.key }.toSet().size)
        // The same teams three hours later aren't this game (kickoff 19:00, on from 22:00).
        val late = item("L", "College Basketball: Ohio State at Michigan State")!!.let { it.copy(start = it.start + 3 * 3600, stop = it.stop + 3 * 3600) }
        assertNull(OtherEvents.match(late, b)); assertEquals("3", OtherEvents.match(late.copy(start = late.start - 4 * 3600, stop = late.stop - 2 * 3600), b)!!.id)
    }

    @Test fun liveGamesWithReplaySoundingNamesStay() {
        fun at(d: String) = java.time.Instant.parse(d + "T19:30:00Z").toEpochMilli()
        val dec = at("2026-12-27")
        for (t in listOf("Champions Classic: Duke vs Kansas", "Top 25 College Basketball: Duke at Kansas", "2026-27 Premier League: Arsenal v Chelsea", "Winter Classic: Bruins at Rangers", "NBA Finals Best of 7: Celtics at Lakers")) assertFalse(t, OtherEvents.notLive(t, dec))
        assertFalse(OtherEvents.notLive("2026-27 Premier League: Arsenal v Chelsea", at("2027-04-10"))); assertFalse(OtherEvents.notLive("2026/2027 La Liga: Betis v Sevilla", at("2027-02-10"))); assertFalse(OtherEvents.notLive("2026 Rose Bowl: Oregon vs. Ohio State", at("2027-01-01")))
        for (t in listOf("Classic Boxing: Ali vs. Frazier", "NBA Classics: Bulls at Jazz", "ESPN Classic: Duke vs Kentucky", "Top 10 Plays: Duke at Kansas", "Top 25 Greatest: Duke at Kansas", "2025-26 Premier League: Arsenal v Chelsea", "Best of Arsenal v Chelsea", "Arsenal v Chelsea (R)", "2019 World Series: Astros at Nationals")) assertTrue(t, OtherEvents.notLive(t, dec))
        assertTrue(OtherEvents.notLive("2026-27 Premier League: Arsenal v Chelsea", at("2027-09-10")))
    }

    @Test fun eventsAnExtraBoardMightKnowWaitForIt() {
        val c = cards(item("S1", "Premier League: Arsenal v Crystal Palace"), item("E2", "ATP Tennis: Sinner vs. Alcaraz"))
        assertEquals(listOf("E2"), stops(c, wait = true).map { it.channel.streamId })
        assertEquals("the one they're on is there at once", setOf("S1", "E2"), stops(c, here = "S1", wait = true).map { it.channel.streamId }.toSet())
        val before = stops(c, here = "S1", wait = true).first { it.channel.streamId == "S1" }
        val b = listOf(BoardGame(SchedJson.fixtures("soccer/all", events(ev(1, "ARS", "CRY", an = "Arsenal", hn = "Crystal Palace")))!!.single()))
        val after = stops(c, here = "S1", board = { b }).first { it.channel.streamId == "S1" }
        assertEquals("its score arriving doesn't swap the card", before.key, after.key); assertTrue(after.scored); assertFalse("Up and Down zap there", after.steps)
    }

    @Test fun untitledGamesOnDifferentChannelsAreDifferentCards() {
        val same = (1..6).map { item("ESPN $it", "College Basketball ᴸᶦᵛᵉ")!! }
        val s = stops(listOf(SportsCard(null, same)))
        assertEquals("one each, still capped", listOf("ESPN 1", "ESPN 2", "ESPN 3", "ESPN 4"), s.map { it.channel.streamId }); assertEquals(4, s.map { it.key }.toSet().size)
        assertEquals("one fight on two channels is one card", 1, stops(listOf(SportsCard(null, listOf(item("P1", "UFC 399", "US| PPV")!!, item("P2", "UFC 399", "US| PPV")!!)))).size)
    }

    @Test fun okTunesTheCardPressedWhateverTheRingDidSince() {
        val a = g(League.NFL, 1); val b = g(League.NFL, 2); val c = g(League.NFL, 3)
        assertEquals("c2", GameZap.tuneList(listOf(c, b, a), b).let { (l, i) -> l[i].streamId })
        val (l, i) = GameZap.tuneList(listOf(c, a), b); assertEquals("c2", l[i].streamId); assertEquals(3, l.size)
    }

    private fun g(l: League, id: Int, mine: Boolean = false) = GameStop(EspnScores.parseScoreboard(l, events(ev(id, "A$id", "H$id")))!!.single(), Channel("c$id", "c$id", "c", null), setOf("c$id"), mine)
    private fun nfl(k: NflChannels.Kind) = GameStop(null, Channel(k.key, k.title, "c", null), setOf(k.key), false, nfl = k, title = k.title, sport = "football")
    private fun event(n: String, sport: String) = GameStop(null, Channel(n, n, "c", null), setOf(n), false, title = n, sport = sport)

    @Test fun theirTeamsThenRedZoneThenTheSportTheyAreWatching() {
        val all = listOf(event("tennis", "tennis"), g(League.NBA, 1), g(League.NFL, 2), nfl(NflChannels.Kind.NETWORK), event("cbb", "basketball"), g(League.NFL, 3, mine = true), nfl(NflChannels.Kind.REDZONE))
        assertEquals(listOf("nfl:3", "nfl:redzone", "nfl:network", "nfl:2", "nba:1", "e:tennis", "e:cbb"), GameZap.order(all, emptyList(), emptySet(), watching = "football").map { it.key })
        assertEquals(listOf("nfl:3", "nfl:redzone", "nfl:network", "nba:1", "e:cbb", "nfl:2", "e:tennis"), GameZap.order(all, emptyList(), emptySet(), watching = "basketball").map { it.key })
    }

    @Test fun upAndDownStepGamesAndRedZoneNeverCardsWithNoScore() {
        val r = listOf(g(League.NFL, 1), nfl(NflChannels.Kind.REDZONE), nfl(NflChannels.Kind.NETWORK), g(League.NFL, 2), event("tennis", "tennis"))
        assertEquals(1, GameZap.step(r, "c1", 1)); assertEquals(3, GameZap.step(r, "redzone", 1)); assertEquals(0, GameZap.step(r, "c2", 1)); assertEquals(3, GameZap.step(r, "c1", -1))
        assertTrue(GameZap.active(true, r, "redzone")); assertFalse(GameZap.active(true, r, "network")); assertFalse(GameZap.active(true, r, "tennis"))
        assertNull(GameZap.step(listOf(r[0], r[4]), "c1", 1))
        // A channel that is both a game's feed and its own card is its own card.
        assertEquals(1, GameZap.indexOf(listOf(r[0].copy(feeds = setOf("c1", "network")), r[2]), "network"))
    }

    @Test fun theRowOpensWithRedZoneBesideTheGameOnNow() {
        val r = listOf(g(League.NFL, 1, mine = true), nfl(NflChannels.Kind.REDZONE), nfl(NflChannels.Kind.NETWORK), g(League.NFL, 2), g(League.NFL, 3), g(League.NFL, 4))
        assertEquals(listOf("nfl:1", "nfl:redzone", "nfl:network", "nfl:4", "nfl:2", "nfl:3"), GameZap.opened(r, "c4").map { it.key })
        assertEquals(r, GameZap.opened(r, "c1")); assertEquals(r, GameZap.opened(r, "news")); assertEquals(r.take(1) + r.drop(3), GameZap.opened(r.take(1) + r.drop(3), "c4"))
    }

    @Test fun aRefreshKeepsThePlaces() {
        val a = event("a", "x"); val b = event("b", "x"); val c = event("c", "x"); val d = event("d", "x")
        assertEquals(listOf("a", "b", "d", "c").map { "e:$it" }, GameZap.hold(listOf("e:a", "e:b", "e:c"), listOf(c, b, d, a)).map { it.key })
        assertEquals(listOf("e:d", "e:c"), GameZap.hold(listOf("e:a", "e:c"), listOf(d, c)).map { it.key })
        assertEquals(listOf("e:c", "e:a"), GameZap.hold(emptyList(), listOf(c, a)).map { it.key })
    }

    @Test fun whatTheyAreWatching() {
        assertEquals("football", OtherEvents.watching(emptyList(), "z", "NFL RED ZONE"))
        assertEquals("basketball", OtherEvents.watching(cards(item("B1", "College Basketball: Ohio State at Michigan State")), "B1", "B1"))
        assertNull(OtherEvents.watching(emptyList(), "z", "NEWS 4"))
    }

    // ------------------------------------------------------------------ 1.49.1 reruns

    private fun soccer(vararg e: String) = SchedJson.fixtures(ExtraBoard.SOCCER.path, events(*e))!!.map(::BoardGame)
    private fun mbb(vararg e: String) = SchedJson.fixtures(ExtraBoard.COLLEGE_BASKETBALL.path, events(*e))!!.map(::BoardGame)
    private fun shown(c: List<SportsCard>, soccer: List<BoardGame>? = null, mbb: List<BoardGame>? = null, here: String? = null, stillOn: (Fixture, Channel) -> Boolean = { _, _ -> false }) =
        stops(c, here, stillOn = stillOn) { if (it == ExtraBoard.SOCCER) soccer else mbb }.map { it.channel.streamId }

    @Test fun aRerunOfAnotherDaysGameIsNotOnNow() {
        // Seen 2026-12-27: Newcastle v Man City, played the day before. Today's board has other games.
        val other = soccer(ev(1, "CRY", "ARS", an = "Crystal Palace", hn = "Arsenal"))
        val c = cards(item("DEMO PREMIER LEAGUE 3", "Newcastle United v Manchester City", "UK| DEMO SPORTS"), item("E2", "Soccer: USA vs. Haiti"), item("E3", "College Basketball: Duke at Kansas"), item("E4", "ATP Tennis: Sinner vs. Alcaraz"))
        assertEquals("nothing known of either board: all offered", setOf("DEMO PREMIER LEAGUE 3", "E2", "E3", "E4"), shown(c).toSet())
        assertEquals("only what no board can tell", listOf("E4"), shown(c, other, mbb(ev(2, "OSU", "MSU", an = "Ohio State", hn = "Michigan State"))))
        assertEquals("a board with no games at all is an answer too", listOf("E4"), shown(c, emptyList(), emptyList()))
        assertEquals("the board that failed hides nothing", setOf("E3", "E4"), shown(c, other).toSet())
        for (id in listOf("DEMO PREMIER LEAGUE 3", "E2", "E3")) assertTrue("$id: the one on now stays", id in shown(c, other, emptyList(), here = id))
    }

    @Test fun aSameDayReAirIsNotOnNow() {
        // Kicked off 19:00, over; shown again from 23:00 to 1:00, outside match()'s window.
        fun late(ch: String, t: String, section: String = "US| ESPN+") = item(ch, t, section)!!.let { it.copy(start = it.start + 4 * 3600, stop = it.start + 6 * 3600) }
        val over = soccer(ev(1, "ARS", "CRY", 0, 1, "post", "FT", "Arsenal", "Crystal Palace")); val on = soccer(ev(1, "ARS", "CRY", 0, 1, an = "Arsenal", hn = "Crystal Palace"))
        val c = cards(late("R1", "Premier League: Arsenal v Crystal Palace"), late("R2", "FA Cup ᴸᶦᵛᵉ: Arsenal v Crystal Palace"), late("R3", "Arsenal v Crystal Palace"))
        assertNull(OtherEvents.match(c[0].best, over)); assertEquals("over, whatever the guide calls it", emptyList<String>(), shown(c, over, emptyList()))
        assertEquals("ESPN still has it on (a late start, extra time)", 3, shown(c.map { it.copy(feeds = it.feeds.map { f -> f.copy(title = f.title + " " + f.channel.name) }) }, on, emptyList()).size)
        assertEquals("over at ESPN, not on that channel yet", listOf("R1"), shown(c.take(1), over, stillOn = { _, _ -> true }))
        // The same two schools can meet twice in a day in different sports: no sport named, nothing claimed.
        assertEquals(listOf("C1"), shown(listOf(SportsCard(null, listOf(late("C1", "Ohio State at Michigan State", "US| BIG TEN")))), emptyList(), mbb(ev(3, "OSU", "MSU", 60, 58, "post", "Final", "Ohio State", "Michigan State"))))
    }

    @Test fun aLiveGameSpelledAnotherWayStays() {
        // Spellings from a public UK guide, 2026-12-26 and 27: one side matches ESPN's name, the other needs an alias.
        val b = soccer(ev(1, "NFO", "MUN", an = "Nottingham Forest", hn = "Manchester United"), ev(2, "WYC", "PET", an = "Wycombe Wanderers", hn = "Peterborough United"), ev(3, "MID", "SHU", an = "Middlesbrough", hn = "Sheffield United"))
        // ESPN's short names, as it sends them.
        val short = b.map { g -> BoardGame(g.f.copy(home = g.f.home.copy(short = mapOf("MUN" to "Man United", "PET" to "Peterborough", "SHU" to "Sheffield Utd")[g.f.home.abbr]!!), away = g.f.away.copy(short = mapOf("NFO" to "Nottm Forest", "WYC" to "Wycombe", "MID" to "Middlesbrough")[g.f.away.abbr]!!))) }
        val c = cards(item("S1", "Premier League: Man Utd v Nott'm Forest"), item("S2", "EFL: P'boro v Wycombe"), item("S3", "EFL: Sheff Utd v Middlesbrough"))
        assertEquals(setOf("S1", "S2", "S3"), shown(c, short).toSet())
        val s = stops(c, board = { short }); assertTrue("both names known by now, so each has its score", s.all { it.fixture != null })
        assertEquals("and not once those are over", emptyList<String>(), shown(c, short.map { BoardGame(it.f.copy(state = "post")) }))
    }

    @Test fun theGuidesOwnLiveMarkCountsWhereEspnMightNotHaveTheGame() {
        val b = soccer(ev(1, "CRY", "ARS", an = "Crystal Palace", hn = "Arsenal"))
        assertEquals("a small cup", listOf("L1"), shown(cards(item("L1", "Live Soccer: Demo Rovers v Demo Albion"), item("L2", "Soccer: Demo Town v Demo Vale")), b))
        assertEquals("a lower division", listOf("L3"), shown(cards(item("L3", "College Basketball ᴸᶦᵛᵉ: Demo Valley at Demo Hills"), item("L4", "College Basketball: Demo Mesa at Demo Plains")), b, emptyList()))
        assertEquals("ESPN has every game of these, so the mark is wrong", emptyList<String>(), shown(cards(item("UK: PREMIER LEAGUE 3", "Live: Newcastle United v Manchester City"), item("L5", "Live La Liga: Betis v Sevilla"), item("L6", "Premier League ᴸᶦᵛᵉ: Newcastle United v Manchester City")), b))
        assertEquals("not that Premier League", listOf("L7"), shown(cards(item("L7", "Live Egyptian Premier League: Demo Ahly v Demo Zamalek")), b))
    }

    @Test fun whatNoBoardCoversIsLeftAlone() {
        val c = cards(item("N1", "Premier League Darts: Littler v Humphries"), item("N2", "Indian Premier League: Mumbai v Chennai"), item("N3", "Fury FC 140: Red vs. Blue"), item("N4", "EHF Champions League: Kiel v Veszprem"),
            item("N5", "Ekstraklasa: Legia v Lech", "PL| SOCCER"), item("N6", "Women's Soccer: Arsenal v Chelsea"), item("N7", "High School Basketball: East at West"), item("N8", "Basketball: Real Madrid v Olympiacos"), item("N9", "College Hockey: Denver at Minnesota"))
        // One at a time: a sport has at most four cards.
        assertEquals(c.map { it.best.channel.streamId }, c.flatMap { shown(listOf(it), emptyList(), emptyList()) })
    }

    @Test fun anOldFightOrSeasonIsNotOnNow() {
        assertEquals(emptyList<String>(), shown(cards(item("F1", "Bellator 298: Storley vs. Ward", "US| MMA"), item("F2", "Bellator MMA: 298: Storley vs. Ward", "US| MMA"), item("F3", "UFC 300: Pereira vs. Hill", "US| PPV"), item("F4", "UFC 248 - Zhang v Joanna", "US| PPV"))))
        assertEquals(setOf("F5", "F6"), shown(cards(item("F5", "UFC 336: Red vs. Blue", "US| PPV"), item("F6", "UFC Fight Night: Green vs. Grey", "US| PPV"))).toSet())
        assertEquals("on now, so it stays", listOf("F1"), shown(cards(item("F1", "Bellator 298: Storley vs. Ward", "US| MMA")), here = "F1"))
        val dec = t0
        for (t in listOf("EFL 24/25: Derby County v QPR", "PL: United v Forest 95/96", "PL: Spurs v Bournemouth Hlts")) assertTrue(t, OtherEvents.old(t, dec))
        for (t in listOf("EFL 26/27: Derby County v QPR", "12/13 Tennis: Red v Blue", "12/27/26 Tennis: Red v Blue", "Boxing: Red vs. Blue 2")) assertFalse(t, OtherEvents.old(t, dec))
    }

    @Test fun aCardIsNeverABareNumberAndTwoNames() {
        assertEquals("Bellator MMA 298: Storley vs. Ward", OtherEvents.title("Bellator MMA: 298: Storley vs. Ward"))
        assertEquals("MMA 298: Storley vs. Ward", OtherEvents.title("LIVE: MMA: 298: Storley vs. Ward"))
        assertEquals("Storley vs. Ward", OtherEvents.title("Bellator 298: Storley vs. Ward"))
        assertEquals("49ers at Chiefs", OtherEvents.title("NFL Football: 49ers at Chiefs")); assertEquals("Arsenal v Chelsea", OtherEvents.title("Premier League: Arsenal v Chelsea"))
    }

    @Test fun aSecondReadWaitsForTheFirst() {
        ExtraScores.clock = { now }; val asked = java.util.concurrent.atomic.AtomicInteger(); val started = java.util.concurrent.CountDownLatch(1); val go = java.util.concurrent.CountDownLatch(1)
        answer { asked.incrementAndGet(); started.countDown(); go.await(5, java.util.concurrent.TimeUnit.SECONDS); events(ev(1, "ARS", "CRY", an = "Arsenal", hn = "Crystal Palace")) }
        val a = kotlin.concurrent.thread { ExtraScores.refresh(ExtraBoard.SOCCER) }; assertTrue(started.await(5, java.util.concurrent.TimeUnit.SECONDS))
        var seen: Int? = null; val b = kotlin.concurrent.thread { ExtraScores.refresh(ExtraBoard.SOCCER); seen = ExtraScores.peek(ExtraBoard.SOCCER)?.size }
        b.join(300); assertTrue("the row reopened: it waits", b.isAlive); go.countDown(); a.join(5_000); b.join(5_000)
        assertEquals(1, seen); assertEquals("one read for both", 1, asked.get())
        // It never waits past the limit, and a read that hangs isn't started twice.
        now += 61_000; val stuck = java.util.concurrent.CountDownLatch(1); val began = java.util.concurrent.CountDownLatch(1); ExtraScores.waitMs = 200
        answer { began.countDown(); stuck.await(10, java.util.concurrent.TimeUnit.SECONDS); events() }
        val c = kotlin.concurrent.thread { ExtraScores.refresh(ExtraBoard.SOCCER) }; assertTrue(began.await(5, java.util.concurrent.TimeUnit.SECONDS))
        val d = kotlin.concurrent.thread { ExtraScores.refresh(ExtraBoard.SOCCER) }; d.join(3_000); assertFalse("gave up", d.isAlive); assertTrue(c.isAlive); stuck.countDown(); c.join(5_000)
    }

    @Test fun theBoardsAreAskedForTodayInTheEast() {
        val asked = ArrayList<String>(); ExtraScores.clock = { now }; answer { asked += it; events() }
        now = java.time.Instant.parse("2026-12-28T07:00:00Z").toEpochMilli(); ExtraScores.refresh(ExtraBoard.SOCCER) // 2 AM Eastern, a game on in Australia
        assertEquals(listOf("20261228", "20261227"), asked.map { it.substringAfter("dates=") })
    }

    @Test fun redZoneOnlyOnSundayAfternoonsInTheSeason() {
        fun on(at: String, live: Int, title: String?) = NflChannels.on(NflChannels.Kind.REDZONE, listOf(NflChannels.Feed(Channel("a", "NFL RED ZONE", "c", null), title)), live, java.time.Instant.parse(at).toEpochMilli()).size
        assertEquals("Sunday 7:20 PM, one 4:25 game left", 1, on("2026-12-28T00:20:00Z", 1, "NFL RedZone")); assertEquals("Sunday 1 PM", 1, on("2026-12-27T18:00:00Z", 8, "NFL RedZone"))
        for ((why, at) in listOf("Sunday night" to "2026-12-28T02:00:00Z", "Monday night" to "2026-12-29T02:00:00Z", "Thursday night" to "2026-12-18T02:00:00Z", "a Saturday" to "2026-12-19T22:00:00Z", "a Sunday morning in London" to "2026-10-11T14:00:00Z", "the playoffs" to "2027-01-17T20:00:00Z", "August" to "2026-08-30T20:00:00Z")) {
            assertEquals(why, 0, on(at, 1, "NFL RedZone")); assertEquals("$why, no guide", 0, on(at, 2, null))
        }
        assertEquals("the last week, and summer time", 2, on("2027-01-10T21:00:00Z", 3, "NFL RedZone") + on("2026-09-13T17:00:00Z", 9, "NFL RedZone"))
        assertEquals("NFL Network is always on", 1, NflChannels.on(NflChannels.Kind.NETWORK, listOf(NflChannels.Feed(Channel("n", "NFL NETWORK", "c", null), null)), 1, java.time.Instant.parse("2026-12-29T02:00:00Z").toEpochMilli()).size)
    }

    // ------------------------------------------------------------------ review of 33ee7fb: a live game is never hidden to be rid of a rerun

    @Test fun yesterdaysBoardFailingIsAFailedRead() {
        now = java.time.Instant.parse("2026-12-28T06:30:00Z").toEpochMilli(); ExtraScores.clock = { now }; var broken = true // 1:30 AM Eastern
        ExtraScores.fetch = { u, parse -> if (broken && "20261227" in u) null else parse((if ("20261227" in u) events(ev(1, "ARS", "CRY", an = "Arsenal", hn = "Crystal Palace")) else events()).reader()) }
        ExtraScores.refresh(ExtraBoard.SOCCER); assertNull("half a board is no board", ExtraScores.peek(ExtraBoard.SOCCER))
        val c = cards(item("S1", "Premier League: Arsenal v Crystal Palace"))
        assertEquals("the late game stays", listOf("S1"), shown(c, ExtraScores.peek(ExtraBoard.SOCCER)))
        broken = false; now += 60_000; ExtraScores.refresh(ExtraBoard.SOCCER); assertEquals(1, ExtraScores.peek(ExtraBoard.SOCCER)!!.size)
        broken = true; now += 61_000; ExtraScores.refresh(ExtraBoard.SOCCER); assertEquals("the last good one stands", 1, ExtraScores.peek(ExtraBoard.SOCCER)!!.size)
    }

    /** A game as ESPN names it: name, short name, place. */
    private fun live(b: ExtraBoard, away: Triple<String, String, String>, home: Triple<String, String, String>, state: String = "in") = SchedJson.fixtures(b.path, events(ev(1, "AAA", "HHH", state = state)))!!.single().let { f ->
        fun side(t: SideTeam, n: Triple<String, String, String>) = t.copy(name = n.first, short = n.second, place = n.third)
        listOf(BoardGame(f.copy(away = side(f.away, away), home = side(f.home, home)))) }
    private fun club(name: String, short: String) = Triple(name, short, "")

    @Test fun aLiveGameIsKnownByOtherNamesToo() {
        fun soc(t: String, a: Triple<String, String, String>, h: Triple<String, String, String>) = assertEquals(t, listOf("S"), shown(cards(item("S", "Premier League: $t")), live(ExtraBoard.SOCCER, a, h)))
        fun col(t: String, a: Triple<String, String, String>, h: Triple<String, String, String>) = assertEquals(t, listOf("B"), shown(cards(item("B", "College Basketball: $t")), mbb = live(ExtraBoard.COLLEGE_BASKETBALL, a, h)))
        soc("Man City (ENG) v PSG (FRA)", club("Manchester City", "Man City"), club("Paris Saint-Germain", "PSG"))
        soc("Paris St Germain v Man. City", club("Manchester City", "Man City"), club("Paris Saint-Germain", "PSG"))
        soc("Sheff Utd v Sheff Wed", club("Sheffield United", "Sheffield Utd"), club("Sheffield Wednesday", "Sheffield Wed"))
        soc("P'boro v M'boro", club("Peterborough United", "Peterborough"), club("Middlesbrough", "Middlesbrough"))
        col("Duke (5) at Kansas (9)", Triple("Duke Blue Devils", "Duke", "Duke"), Triple("Kansas Jayhawks", "Kansas", "Kansas"))
        col("St. John\u2019s at Connecticut", Triple("St. John's Red Storm", "St John's", "St. John's"), Triple("UConn Huskies", "UConn", "UConn"))
        col("Southern California at Mississippi", Triple("USC Trojans", "USC", "USC"), Triple("Ole Miss Rebels", "Ole Miss", "Ole Miss"))
        col("Brigham Young at Southern Methodist", Triple("BYU Cougars", "BYU", "BYU"), Triple("SMU Mustangs", "SMU", "SMU"))
        col("Central Florida at Texas Christian", Triple("UCF Knights", "UCF", "UCF"), Triple("TCU Horned Frogs", "TCU", "TCU"))
        // A spelling nobody listed: a word they share is enough to keep it, never enough for a score.
        val odd = stops(cards(item("O", "Soccer: Gladbach v Fortuna Dssd")), board = { live(ExtraBoard.SOCCER, club("Borussia Monchengladbach Gladbacher", "Gladbacher"), club("Dusseldorf", "Dusseldorf")) })
        assertEquals(1, odd.size); assertNull(odd.single().fixture)
    }

    @Test fun otherNamesGetTheRightScoreOrNone() {
        fun one(t: String, b: List<BoardGame>) = OtherEvents.match(item("B", t)!!, b)?.id
        val duke = live(ExtraBoard.COLLEGE_BASKETBALL, Triple("Duke Blue Devils", "Duke", "Duke"), Triple("Miami Hurricanes", "Miami", "Miami"))
        assertEquals("1", one("College Basketball: Duke (5) at Miami (9)", duke)); assertNull("Miami of Ohio isn't Miami", one("College Basketball: Duke at Miami (OH)", duke)); assertNull("the women's", one("College Basketball: Duke (W) at Miami (W)", duke))
        val miss = live(ExtraBoard.COLLEGE_BASKETBALL, Triple("Duke Blue Devils", "Duke", "Duke"), Triple("Ole Miss Rebels", "Ole Miss", "Ole Miss"))
        assertNull(one("College Basketball: Duke at Mississippi State", miss)); assertNull(one("College Basketball: Duke at Southern Mississippi", miss)); assertEquals("1", one("College Basketball: Duke at Mississippi", miss))
        val unc = live(ExtraBoard.COLLEGE_BASKETBALL, Triple("Duke Blue Devils", "Duke", "Duke"), Triple("North Carolina Tar Heels", "North Carolina", "North Carolina"))
        assertEquals("1", one("College Basketball: Duke at UNC", unc)); assertNull(one("College Basketball: Duke at UNC Asheville", unc))
    }

    @Test fun onlyWhatIsPlainlySoccerIsHeldToTheSoccerBoard() {
        for (t in listOf("Bangladesh Premier League: Reds v Blues", "Live Caribbean Premier League: Reds v Blues", "Lanka Premier League: Reds v Blues", "ICC World Cup: India v Australia", "FIBA World Cup: Spain v France", "World Cup: Spain v France", "ONE FC: Red vs. Blue",
            "Champions League: Kiel v Veszprem", "Premier League 2: Arsenal v Chelsea", "Bundesliga: Bayern v Alba Berlin", "Live Serie A: Milano v Bologna", "Frauen Bundesliga: Bayern v Wolfsburg", "Serie A Femminile: Roma v Juventus", "Soccer: Arsenal (W) v Chelsea (W)", "Live: Adelaide U W v Mariners W"))
            assertEquals(t, listOf("X"), shown(cards(item("X", t)), emptyList(), emptyList()))
        for (t in listOf("Premier League: Reds v Blues", "Live English Premier League: Reds v Blues", "UEFA Champions League: Reds v Blues", "Soccer: Bundesliga: Reds v Blues", "La Liga: Reds v Blues", "FA Cup: Reds v Blues"))
            assertEquals(t, emptyList<String>(), shown(cards(item("X", t)), emptyList(), emptyList()))
        assertEquals("a channel's number is no Premier League 2", emptyList<String>(), shown(cards(item("UK: PREMIER LEAGUE 2", "Reds v Blues")), emptyList(), emptyList()))
    }

    @Test fun aGameAboutToStartUnderAnotherNameStays() {
        val c = cards(item("S", "Premier League: Man Utd v Nottm Frst")); fun b(state: String) = live(ExtraBoard.SOCCER, club("Nottingham Forest", "Nottm Forest FC"), club("Manchester United", "Man Utd"), state)
        assertEquals("ESPN is slow to say it began", listOf("S"), shown(c, b("pre"))); assertEquals(emptyList<String>(), shown(c, b("post")))
        val hours = c.map { it.copy(feeds = it.feeds.map { f -> f.copy(start = f.start - 4 * 3600, stop = f.stop - 4 * 3600) }) }
        assertEquals("tonight's game, not this programme's", emptyList<String>(), shown(hours, b("pre")))
    }

    @Test fun aBoardStillOnItsWayHoldsItsEventsBack() {
        ExtraScores.clock = { now }; val b = ExtraBoard.SOCCER; val c = cards(item("S1", "Premier League: Arsenal v Crystal Palace"), item("E2", "ATP Tennis: Sinner vs. Alcaraz"))
        fun row() = OtherEvents.stops(c, { it.best.channel }, now, board = ExtraScores::peek, wait = ExtraScores::waiting).map { it.channel.streamId }.toSet()
        assertEquals("never read", setOf("E2"), row())
        answer { events(ev(1, "ARS", "CRY", an = "Arsenal", hn = "Crystal Palace")) }; ExtraScores.refresh(b); assertEquals(setOf("S1", "E2"), row())
        now += 10 * 60_000; assertEquals("back after a pause, the old board gone", setOf("E2"), row())
        ExtraScores.fetch = { _, _ -> null }; ExtraScores.refresh(b); assertEquals("asked and got nothing: listed by title", setOf("S1", "E2"), row())
        now += 5 * 60_000; assertEquals("and it stays while the next try is due", setOf("S1", "E2"), row())
        answer { events() }; ExtraScores.refresh(b); assertEquals(setOf("E2"), row())
    }

    @Test fun aStageADateOrAnHourIsNoOldSeasonOrFight() {
        for (t in listOf("Cycling: Stage 20/21", "Tennis: Round 16/17", "Rugby: Reds v Blues 25/26 Dec", "Dec 25/26: Reds v Blues", "UFC 8 PM: Main Card", "UFC 10:30 Prelims", "UFC 7pm Red vs. Blue")) assertFalse(t, OtherEvents.old(t, t0))
        for (t in listOf("EFL 24/25: Reds v Blues", "PL: Reds v Blues 95/96", "SPFL 24/25 : Reds v Blues", "UFC 248 - Red v Blue", "UFC 8: Red v Blue", "PL (24/25) Reds v Blues")) assertTrue(t, OtherEvents.old(t, t0))
    }

    // ------------------------------------------------------------------ 1.49.1: the Sports list says the same

    @Test fun theSportsListAndTheRowAgree() {
        val soc = soccer(ev(1, "CRY", "ARS", an = "Crystal Palace", hn = "Arsenal"), ev(2, "LEE", "AVL", 1, 0, "post", "FT", "Leeds United", "Aston Villa")); val col = mbb(ev(3, "OSU", "MSU", an = "Ohio State", hn = "Michigan State"))
        val was = listOf("Premier League: Newcastle United v Manchester City", "Premier League: Leeds Utd v Aston Villa", "College Basketball: Duke at Kansas", "NBA Basketball: Nuggets at Lakers", "Bellator 298: Storley vs. Ward",
            "EFL 24/25: Derby County v QPR", "PL: Spurs v Bournemouth Hlts", "2019 World Series: Astros at Nationals", "Classic Boxing: Ali vs. Frazier", "Wimbledon Replay: Sinner v Alcaraz")
        val on = listOf("Premier League: Crystal Palace v Arsenal", "College Basketball: Ohio State at Michigan State", "ATP Tennis: Sinner vs. Alcaraz", "UFC 399: Red vs. Blue", "Champions Classic: Duke vs Ohio State", "World Cup: Spain v France", "Women's College Basketball: Ohio at Michigan", "Live Soccer: Demo Rovers v Demo Albion")
        val judge = RerunJudge(); val board = { b: ExtraBoard -> if (b == ExtraBoard.SOCCER) soc else col }
        for ((want, titles) in listOf(true to was, false to on)) for (t in titles) {
            val i = item("X", t)!!
            assertEquals(t, want, judge.isRerun(i, t0, { true }, board) { it.state == "in" })
            assertEquals("the row: $t", want, OtherEvents.stops(cards(i), { it.best.channel }, t0, board = board, judge = judge).isEmpty())
            assertEquals("$t: the badge", if (want) "REPLAY" else "LIVE", me.proctor.shieldplayer.SportsBadge.of(true, i.event, i.title, want, 0, 0).second)
        }
        // Not known, so as before: no board read, a pro game with its board unread, a show about a game.
        for ((t, l) in listOf("Premier League: Newcastle United v Manchester City" to true, "NBA Basketball: Nuggets at Lakers" to false, "NFL Pregame: Broncos at Chiefs" to false)) assertFalse(t, RerunJudge().isRerun(item("X", t)!!, t0, { l }, { null }) { true })
        assertFalse("colleges share the pros' nicknames", RerunJudge().isRerun(item("X", "College Basketball: Panthers at Eagles")!!, t0, { true }, { null }) { true })
    }

    @Test fun aRerunStaysOneUntilTheBoardHasThatVeryGame() {
        val judge = RerunJudge(); val i = item("X", "Premier League: Newcastle United v Manchester City")!!; fun say(b: List<BoardGame>?) = judge.isRerun(i, t0, { true }, { if (it == ExtraBoard.SOCCER) b else null }) { it.state == "in" }
        assertFalse(say(null)); assertTrue(say(emptyList())); assertTrue("the board went quiet", say(null))
        val later = live(ExtraBoard.SOCCER, club("Manchester City", "Man City"), club("Everton", "Everton")).map { BoardGame(it.f.copy(startMs = it.f.startMs + 5 * 3600_000L)) }
        assertTrue("City's game of today came on", say(later)); assertFalse("a list opened only then can't tell", RerunJudge().isRerun(i, t0, { true }, { later }) { true })
        // The row goes by the same memory.
        assertTrue(OtherEvents.stops(cards(i), { it.best.channel }, t0, board = { later }, judge = judge).isEmpty())
        assertFalse("this very game", say(live(ExtraBoard.SOCCER, club("Manchester City", "Man City"), club("Newcastle United", "Newcastle")))); assertFalse(say(null))
        for (n in 1..900) judge.isRerun(item("C$n", "Bellator 298: Storley vs. Ward")!!, t0, { true }, { null }) { true }
        assertEquals(RerunJudge.MAX, judge.size())
    }

    @Test fun replaysComeLastAndNothingMovesWhileTheListIsOpen() {
        val plan = me.proctor.shieldplayer.SportsNowPlan; val l = listOf("a", "b", "c", "d").map { SportsCard(null, listOf(item(it, "ATP Tennis: Sinner vs. Alcaraz")!!)) }
        fun row(cards: List<SportsCard>, keep: List<String>, vararg replay: String) = plan.arrange(cards, keep) { it.best.channel.streamId in replay }.map { it.best.channel.streamId }
        assertEquals(listOf("b", "d", "a", "c"), row(l, emptyList(), "a", "c"))
        val keep = listOf("b", "d", "a", "c").map { "c:$it" }
        assertEquals("a badge changed: no card moves", listOf("b", "d", "a", "c"), row(l, keep, "b")); assertEquals("one ended", listOf("b", "a", "c"), row(l.filter { it.best.channel.streamId != "d" }, keep, "a"))
        assertEquals("a new one goes in beside its neighbour, before the replays", listOf("b", "d", "a", "c"), row(l, keep - "c:d", "a", "c"))
    }

    @Test fun aProGameIsOnlyMissingFromAWholeAndRecentBoard() {
        now = java.time.Instant.parse("2026-12-28T06:30:00Z").toEpochMilli(); GameData.clock = { now }; var broken = true
        GameData.fetch = { u, _ -> if (broken && "20261227" in u) null else events(ev(1, "DEN", "LAL")) }
        GameData.scoreboard(League.NBA); assertFalse("yesterday's half is missing", GameData.loaded(League.NBA)); assertEquals(0, GameData.cached().size)
        broken = false; now += 60_000; GameData.scoreboard(League.NBA); assertTrue(GameData.loaded(League.NBA)); assertEquals(1, GameData.cached().size)
        now += 10 * 60_000; assertFalse("ten minutes old", GameData.loaded(League.NBA))
    }

    // ------------------------------------------------------------------ review of 1443c71

    private val kansas = Triple("Kansas Jayhawks", "Kansas", "Kansas"); private val duke = Triple("Duke Blue Devils", "Duke", "Duke")

    @Test fun anAllDayBlockIsLiveWhenItsGameIs() {
        val judge = RerunJudge(); val i = item("X", "College Basketball: Duke at Kansas")!!.let { it.copy(stop = it.start + 10 * 3600) }
        fun at(h: Int, state: String) = live(ExtraBoard.COLLEGE_BASKETBALL, duke, kansas, state).map { BoardGame(it.f.copy(startMs = i.start * 1000 + h * 3600_000L)) }
        fun say(b: List<BoardGame>, j: RerunJudge = judge) = j.isRerun(i, t0, { true }, { if (it == ExtraBoard.COLLEGE_BASKETBALL) b else null }) { it.state == "in" }
        assertFalse("tips off in five hours, inside the block", say(at(5, "pre"))); assertFalse("and it's on", say(at(5, "in")))
        assertTrue("tomorrow's game is another one", say(at(20, "pre"), RerunJudge()))
        val was = RerunJudge(); assertTrue(say(emptyList(), was)); assertFalse("both teams, on now: whatever was said before", say(at(5, "in"), was))
        assertTrue("over", say(at(5, "post"), was))
    }

    @Test fun anotherCompetitionIsNoMissingProGame() {
        fun was(t: String, ch: String = "X", section: String = "US| ESPN+") = RerunJudge().isRerun(item(ch, t, section)!!, t0, { true }, { null }) { true }
        for (t in listOf("Big Bash League: Brisbane Heat v Sydney Thunder", "BBL: Hobart Hurricanes v Melbourne Stars", "NBL Basketball: Illawarra Hawks v Sydney Kings", "Live NRL: Titans v Raiders", "AFL: Giants v Lions", "High School Football: Eagles at Panthers", "NBA Summer League: Lakers vs Warriors",
            "Basketball: Illawarra Hawks v Sydney Kings")) assertFalse(t, was(t))
        assertFalse(was("Titans v Raiders", "NRL 1")); assertFalse(was("Giants v Lions", section = "AU| AFL SPORTS"))
        for (t in listOf("NBA Basketball: Nuggets at Lakers", "NFL Football: Las Vegas Raiders at Tennessee Titans", "NHL: St. Louis Blues vs. New York Rangers", "NFL: the Raiders at Titans", "MLB Baseball: Tampa Bay Rays at Boston Red Sox")) assertTrue(t, was(t))
    }

    @Test fun aClassicWithTeamsIsNoRerun() {
        for (t in listOf("World Baseball Classic: USA v Japan", "Golf Classic: Round 2", "College Basketball Classic: Duke at Kansas")) assertFalse(t, OtherEvents.notLive(t, t0))
        for (t in listOf("College Football Classic", "ESPN Classic: Duke vs Kentucky", "Classic Boxing: Ali vs. Frazier")) assertTrue(t, OtherEvents.notLive(t, t0))
    }

    @Test fun aMatchedGameSetsTheMemoryRight() {
        val judge = RerunJudge(); val i = item("X", "NBA Basketball: Nuggets at Lakers")!!; fun say(loaded: Boolean) = judge.isRerun(i, t0, { loaded }, { null }) { true }
        assertTrue(say(true)); assertTrue(say(false)); judge.game(listOf(i), over = false); assertFalse("its game was on", say(false))
        judge.game(listOf(i), over = true); assertTrue("finished, and the board has gone quiet since", say(false))
    }
}
