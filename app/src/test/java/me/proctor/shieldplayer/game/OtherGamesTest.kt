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
        OtherEvents.stops(c, { it.best.channel }, t0, here, watching, loaded, board, wait, stillOn)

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
        fun on(live: Int, vararg f: NflChannels.Feed) = NflChannels.on(NflChannels.Kind.REDZONE, f.toList(), live).map { it.channel.streamId }
        assertEquals(emptyList<String>(), on(0, f("a", "NFL RedZone")))
        assertEquals(listOf("a", "b"), on(1, f("a", "NFL RedZone"), f("b", null), f("c", "Off Air")))
        assertEquals(emptyList<String>(), on(5, f("a", "NFL RedZone returns Sunday"), f("b", null)))
        assertEquals(emptyList<String>(), on(5, f("a", "Paid Programming")))
        assertEquals("no guide: only with games side by side", emptyList<String>(), on(1, f("a", null)))
        assertEquals(listOf("a"), on(2, f("a", null)))
        assertEquals(1, NflChannels.on(NflChannels.Kind.NETWORK, listOf(f("n", "NFL GameDay Live")), 1).size)
        assertEquals(0, NflChannels.on(NflChannels.Kind.NETWORK, listOf(f("n", "NFL GameDay Live")), 0).size)
    }

    @Test fun otherSportsAreRealEventsOnly() {
        val real = cards(item("E1", "Premier League: Arsenal v Crystal Palace"), item("E2", "ATP Tennis: Sinner vs. Alcaraz"), item("E3", "UFC 330", "US| PPV"),
            item("E4", "College Basketball ᴸᶦᵛᵉ"), item("E5", "Six Nations Rugby: Ireland v France"))
        assertEquals(setOf("Arsenal v Crystal Palace", "Sinner vs. Alcaraz", "UFC 330", "College Basketball", "Ireland v France"), stops(real).map { it.name }.toSet())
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
        assertEquals("one fight on two channels is one card", 1, stops(listOf(SportsCard(null, listOf(item("P1", "UFC 330", "US| PPV")!!, item("P2", "UFC 330", "US| PPV")!!)))).size)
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
}
