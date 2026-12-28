package me.proctor.shieldplayer.game

import me.proctor.shieldplayer.Channel
import me.proctor.shieldplayer.SportTag
import me.proctor.shieldplayer.SportsCard
import me.proctor.shieldplayer.SportsItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 1.23 sports round (docs/design/spec.md "1.23"). Every name here is made up. */
class SportsRoundTest {
    private fun t(abbr: String, score: String? = null) = GameTeam(abbr, abbr, abbr, abbr, abbr, score, null, null)
    private fun game(id: String, away: String, home: String, state: String = "in", detail: String = "10:23 - 2nd", period: Int? = 2, clock: String? = "10:23",
                     a: String? = "7", h: String? = "10", start: Long = 1_796_580_000_000L, league: League = League.NFL, odds: Odds? = null) =
        Game(id, league, start, "", "", state, detail, clock, period, t(home, h), t(away, a), "2nd & 7 at DEN 35", away, null, odds, null)

    private fun row(name: String, team: String, pos: String, slot: String, proj: Double?, act: Double?, opp: Boolean = false, status: String? = null) =
        FantasyRow(name, team, pos, slot, proj, act, opp, status)

    private fun view(rows: List<FantasyRow>, mu: Matchup? = Matchup(13, 65.6, 138.8, "Sample Rivals", 48.4, 109.5), login: Boolean = false, stale: Boolean = false) =
        FeedView(rows, login, stale, mu)

    // ------------------------------------------------------------------ period words

    @Test fun breaksAreSaidInPlainWords() {
        assertEquals("Halftime", PeriodWords.breakWords(League.NFL, "END QUARTER 2"))
        assertEquals("Halftime", PeriodWords.breakWords(League.NFL, "Halftime"))
        assertEquals("Halftime", PeriodWords.breakWords(League.NBA, "End of 2nd Quarter"))
        assertEquals("End of the 1st", PeriodWords.breakWords(League.NFL, "END QUARTER 1"))
        assertEquals("End of the 1st", PeriodWords.breakWords(League.NFL, "End of 1st"))
        assertEquals("End of the 3rd", PeriodWords.breakWords(League.NFL, "End of 3rd"))
        assertEquals("End of the 4th", PeriodWords.breakWords(League.NFL, "end quarter 4"))
        assertEquals("End of overtime", PeriodWords.breakWords(League.NFL, "End of 5th"))
        assertEquals("End of the 2nd", PeriodWords.breakWords(League.NHL, "End of 2nd"))
        assertEquals("End of the 1st", PeriodWords.breakWords(League.NHL, "1st Intermission"))
        assertEquals("End of the 11th", PeriodWords.breakWords(League.MLB, "End 11th"))
        assertNull(PeriodWords.breakWords(League.NFL, "10:23 - 2nd"))
        assertNull(PeriodWords.breakWords(League.NFL, "Final"))
        assertNull(PeriodWords.breakWords(League.NFL, null))
        assertEquals("10:23 - 2nd", PeriodWords.detail(League.NFL, "10:23 - 2nd"))
        assertEquals("MIA 7 \u00B7 DEN 10  \u00B7  Halftime", PeriodWords.gameLine(game("1", "MIA", "DEN", detail = "END QUARTER 2")))
        assertEquals("MIA 7 \u00B7 DEN 10  \u00B7  Final", PeriodWords.gameLine(game("1", "MIA", "DEN", state = "post", detail = "Final")))
        assertEquals("MIA at DEN  \u00B7  4:05 PM", PeriodWords.gameLine(game("1", "MIA", "DEN", state = "pre", detail = "4:05 PM")))
    }

    // ------------------------------------------------------------------ the strip

    @Test fun stripMatchupPageAndItsFallbacks() {
        val g = game("1", "MIA", "DEN")
        val s = StripText.of(g, view(emptyList()), null)
        assertEquals("You 65.6 vs Sample Rivals 48.4", s.line1)
        assertEquals("86% to win  \u00B7  proj 138.8 to 109.5", s.line2)
        assertNull(s.line3); assertNull(s.note)
        // A break shows in plain words, never ESPN's raw text.
        assertEquals("Halftime", StripText.of(g.copy(detail = "END QUARTER 2"), view(emptyList()), null).line3)
        // Behind: their side is named.
        assertEquals("Sample Rivals projected to win by 3.0", Lineup.projectedWinner(Matchup(13, 1.0, 100.0, "Sample Rivals", 2.0, 103.0)))
        // No fantasy: the game line, halftime-aware, and a quiet note why.
        val nba = StripText.of(g.copy(league = League.NBA, detail = "Halftime"), view(emptyList()), null)
        assertEquals("MIA 7 \u00B7 DEN 10  \u00B7  Halftime", nba.line1)
        assertEquals("Fantasy shows during NFL games", nba.note)
        assertNull("no hub: never mentioned", StripText.of(g, null, null).note); assertNull(StripText.of(g.copy(league = League.NBA), null, null).note)
        assertEquals("Fantasy needs a fresh login on the Pi", StripText.of(g, view(emptyList(), login = true), null).note)
        // 1.40: no active matchup hides the fantasy part of the strip: the game line alone, no note.
        assertEquals(null, StripText.of(g, view(emptyList(), mu = null), null).note)
        assertEquals(null, StripText.of(g, view(emptyList(), mu = null), null).line2)
        assertEquals("No fantasy matchup this week", StripText.noFantasyReason(g, view(emptyList(), mu = null)))
        assertNull(StripText.of(g, null, null).line2)
    }

    @Test fun stripBetsAndLinesPages() {
        val odds = Odds("DEN -3.5", "44.5", "-180", "155", "Sample Book")
        val g = game("1", "MIA", "DEN", odds = odds)
        val bets = FeedView(listOf(
            BetRow("KXNFLGAME-26DEC06MIADEN-DEN", "", "yes", 10, 58, 61, "active", ""),
            BetRow("KXNFLGAME-26DEC06MIADEN-DEN", "Denver", "", 0, null, 92, "quote", ""),
            BetRow("KXNFLGAME-26DEC06MIADEN-MIA", "Miami", "", 0, null, 9, "quote", "")), false, false)
        val b = StripText.page(StripPage.BETS, g, null, bets, odds, emptyList())
        assertEquals("Your bet: Yes DEN  \u00B7  10 at 58¢  \u00B7  now 92¢", b.line1)
        assertEquals("No open bets on this game", StripText.page(StripPage.BETS, g, null, FeedView(emptyList(), false, false), odds, emptyList()).line1)
        // Honest when it can't know (review B 8): never "No open bets" without the feed.
        assertEquals("Kalshi needs your Pi hub", StripText.page(StripPage.BETS, g, null, null, odds, emptyList()).line1)
        val l = StripText.page(StripPage.LINES, g, null, bets, odds, emptyList())
        assertEquals("Spread DEN -3.5  \u00B7  O/U 44.5", l.line1)
        assertEquals("ML MIA +155 DEN -180  \u00B7  Kalshi MIA 9¢ DEN 92¢", l.line2)
        assertEquals("No lines for this game", StripText.page(StripPage.LINES, g.copy(odds = null), null, null, null, emptyList()).line1)
        // The pages wrap both ways.
        assertEquals(StripPage.BETS, StripPage.MATCHUP.step(1, StripPage.pages(Betting.LINES))); assertEquals(StripPage.LINES, StripPage.MATCHUP.step(-1, StripPage.pages(Betting.LINES)))
        assertEquals(StripPage.MATCHUP, StripPage.parse("nonsense"))
    }

    /** 1.46: on a TV with no hub, nothing says it needs one. */
    @Test fun noHubNothingIsSaidAboutIt() {
        val g = game("1", "MIA", "DEN", odds = Odds("DEN -3.5", "44.5", "-180", "155", "Sample Book"))
        val said = BetsPlan.lines(g, g.odds, null, emptyList(), hub = false).map { it.text } + FantasyLines.of(null, emptyList(), g, null, java.util.TimeZone.getDefault()).map { it.text } +
            listOf(StripText.of(g, null, null), StripText.page(StripPage.BETS.on(StripPage.pages(Betting.LINES, hub = false)), g, null, null, g.odds, emptyList())).flatMap { listOfNotNull(it.line1, it.line2, it.line3, it.note) }
        assertTrue(said.any { it.contains("DEN -3.5") }); assertTrue("$said", said.none { Regex("(?i)hub|fantasy|kalshi").containsMatchIn(it) })
        assertEquals(listOf(StripPage.MATCHUP, StripPage.LINES), StripPage.pages(Betting.LINES, hub = false))
    }

    @Test fun stripEventsQueueAndNoneIsDropped() {
        val q = StripQueue(showMs = 30_000)
        assertNull(q.current(0))
        q.push("first"); q.push("second"); q.push("third")
        assertEquals("first", q.current(1_000))
        assertEquals("first", q.current(30_999))
        assertEquals("second", q.current(31_000))
        // Even after a long gap each waiting event still gets its full turn (none skipped).
        assertEquals("third", q.current(500_000))
        assertEquals("third", q.current(529_000))
        assertNull(q.current(530_001))
        // While the strip has focus nothing interrupts; the event waits and then gets its whole turn.
        q.push("held")
        assertNull(q.current(600_000, paused = true))
        assertEquals("held", q.current(700_000))
        assertEquals("held", q.current(729_000))
        assertEquals(0, StripQueue().apply { current(0) }.size())
        val big = StripQueue(cap = 3); repeat(5) { big.push("e$it") }
        assertEquals(3, big.size())
    }

    // ------------------------------------------------------------------ fantasy lineup

    @Test fun lineupGroupsAllStartersPlayingYetDoneAndMutesByeAndOut() {
        val now = 1_796_580_000_000L
        val week = listOf(game("1", "MIA", "DEN", state = "in"), game("2", "SEA", "KC", state = "pre", start = now + 3_600_000),
            game("3", "CLE", "NE", state = "pre", start = now + 7_200_000), game("4", "AAA", "BBB", state = "post"))
        val rows = listOf(
            row("Quinn Sample", "DEN", "QB", "QB", 20.0, 12.4),
            row("Rory Example", "KC", "RB", "RB", 14.0, null),
            row("Wes Madeup", "NE", "WR", "WR", 10.0, null),
            row("Tara Pretend", "BBB", "TE", "TE", 8.0, 9.1),
            row("Kip Fiction", "XYZ", "K", "K", 0.0, null),              // no game this week: bye
            row("Out Person", "KC", "WR", "FLEX", 0.0, null, status = "OUT"),
            row("Live Two", "MIA", "WR", "WR", 11.0, 15.0),
            row("Bench Body", "DEN", "RB", "Bench", 5.0, 2.0),
            row("Their Back", "", "RB", "RB", 9.0, 4.0, opp = true))
        val g = Lineup.group(rows, week, week[0])
        assertEquals(listOf("Live Two", "Quinn Sample", "Rory Example", "Wes Madeup", "Out Person", "Tara Pretend", "Kip Fiction"), g.map { it.row.player })
        assertEquals(listOf(PlayState.PLAYING, PlayState.PLAYING, PlayState.YET, PlayState.YET, PlayState.YET, PlayState.DONE, PlayState.BYE), g.map { it.state })
        assertEquals(listOf(true, true, false, false, false, false, false), g.map { it.onScreen })
        assertEquals(listOf("Out Person", "Kip Fiction"), g.filter { it.muted }.map { it.row.player })
        // No board at all: nothing claimed (no bye).
        assertEquals(PlayState.YET, Lineup.stateOf("XYZ", emptyList()).first)
        // The lines: matchup header, projection, then labelled groups; the bench and the opponent never show.
        val lines = FantasyLines.of(view(rows), week, week[0], "+6.0 L. Two, yours", java.util.TimeZone.getTimeZone("America/Denver"))
        assertEquals(listOf("You 65.6 vs Sample Rivals 48.4", "86% to win  \u00B7  proj 138.8 to 109.5", "+6.0 L. Two, yours", "Playing now"), lines.take(4).map { it.text })
        assertEquals(listOf("Playing now", "Yet to play", "Done", "On bye"), lines.filter { it.kind == PanelLine.Kind.LABEL }.map { it.text })
        val quinn = lines.first { it.text.startsWith("QB Q. Sample") }
        assertEquals("QB Q. Sample  12.4", quinn.text)
        assertTrue(quinn.sub!!.contains("on screen"))
        assertEquals(PanelLine.Kind.ACCENT, quinn.kind)
        assertEquals(PanelLine.Kind.MUTED, lines.first { it.text.startsWith("WR O. Person") }.kind)
        assertTrue(lines.first { it.text.startsWith("WR O. Person") }.sub!!.contains("out"))
        assertTrue(lines.none { "Bench" in it.text || "Their" in it.text || "B. Body" in it.text })
        assertTrue(lines.first { it.text.startsWith("RB R. Example") }.sub!!.contains("Sun"))
        assertTrue(FantasyLines.of(null, week, null, null, java.util.TimeZone.getDefault()).isEmpty())
    }

    // ------------------------------------------------------------------ the scoring diff

    @Test fun scoringPlaysAreTheDiffBetweenSnapshots() {
        val a = view(listOf(row("Jane Q Doe", "DEN", "WR", "WR", 10.0, 4.0), row("Al Small", "KC", "RB", "RB", 9.0, 3.0),
            row("Sam Rival", "", "QB", "QB", 15.0, 10.0, opp = true), row("Ben Ched", "DEN", "RB", "Bench", 5.0, 1.0)))
        val b = view(listOf(row("Jane Q Doe", "DEN", "WR", "WR", 10.0, 10.0), row("Al Small", "KC", "RB", "RB", 9.0, 4.4),
            row("Sam Rival", "", "QB", "QB", 15.0, 14.0, opp = true), row("Ben Ched", "DEN", "RB", "Bench", 5.0, 9.0)))
        val evs = FantasyDiff.events(a, b, 1_000)
        // A touchdown on each side; a few yards (+1.4) and the bench (+8, it doesn't count) are not events.
        assertEquals(listOf("+6.0 J. Doe, yours", "+4.0 S. Rival, theirs"), evs.map { FantasyDiff.line(it) })
        assertEquals(6.0, FantasyDiff.event(a, b, 1_000)!!.points, 1e-9)
        assertTrue(FantasyDiff.events(null, b, 0).isEmpty())
        assertTrue(FantasyDiff.events(a, view(emptyList(), login = true), 0).isEmpty())
        // No opponent players in the feed: their total stands in, named by their team.
        val t1 = view(emptyList(), Matchup(13, 50.0, null, "Sample Rivals", 40.0, null)); val t2 = view(emptyList(), Matchup(13, 50.0, null, "Sample Rivals", 46.0, null))
        assertEquals("+6.0 Sample Rivals, theirs", FantasyDiff.line(FantasyDiff.events(t1, t2, 0).single()))
        // Held about 30 s on Compact, then quiet.
        val e = evs.first()
        assertEquals("Your J. Doe +6.0", FantasyDiff.text(e, 1_000 + 29_000))
        assertNull(FantasyDiff.text(e, 1_000 + 30_001))
        assertEquals("D. Sample", FantasyDiff.shortName("Dee Sample Jr."))
        assertEquals("Sample D/ST", FantasyDiff.shortName("Sample D/ST", "D/ST"))
    }

    // ------------------------------------------------------------------ bets

    private val liveCin = game("9", "CIN", "CLE", a = "17", h = "10")

    @Test fun betsTabOrderThisGameOtherLiveGamesThenLines() {
        val g = game("1", "MIA", "DEN", odds = Odds("DEN -3.5", "44.5", "-180", "155", "Sample Book"))
        val pre = game("5", "SEA", "KC", state = "pre")
        val v = FeedView(listOf(
            BetRow("KXNFLGAME-26DEC06CINCLE-CIN", "", "yes", 4, 40, 55, "active", ""),
            BetRow("KXNFLGAME-26DEC06MIADEN-DEN", "", "no", 10, 30, 61, "active", ""),
            BetRow("KXNFLGAME-26DEC06SEAKC-KC", "", "yes", 2, 50, 50, "active", ""),      // not live yet: left out
            BetRow("KXNFLGAME-26DEC06MIADEN-DEN", "Denver", "", 0, null, 92, "quote", ""),
            BetRow("KXNFLGAME-26DEC06MIADEN-MIA", "Miami", "", 0, null, 9, "quote", ""),
            BetRow("KXNBAGAME-26DEC05AAABBB-AAA", "", "yes", 5, 50, null, "settled", "yes")), false, false)
        val l = BetsPlan.lines(g, g.odds, v, listOf(g, liveCin, pre))
        assertEquals(listOf("Your bets on this game", "No DEN  \u00B7  10 at 30¢  \u00B7  now 8¢",
            "Your bets on other live games", "CIN 17 \u00B7 CLE 10  \u00B7  Yes CIN  \u00B7  4 at 40¢  \u00B7  now 55¢",
            "This game's lines", "Spread  DEN -3.5", "Over/under  44.5", "Moneyline  MIA +155  \u00B7  DEN -180", "Kalshi to win  MIA 9¢  \u00B7  DEN 92¢",
            "From ESPN (Sample Book) and Kalshi. For information only."), l.map { it.text })
        assertEquals(listOf(1, 1, 2, 2, 3, 3, 3, 3, 3, 3), l.map { it.section })
        // No bets: the lines are the only section. Never any order or "bet" prompt.
        val none = BetsPlan.lines(g, g.odds, FeedView(emptyList(), false, false), listOf(g))
        assertTrue(none.all { it.section == 3 })
        assertTrue((l + none).none { Regex("(?i)place|buy|sell|bet now|wager").containsMatchIn(it.text) })
        // No hub, no odds: still the section, honest about it.
        assertEquals(listOf("This game's lines", "No lines for this game", "Kalshi needs your Pi hub", "From ESPN and Kalshi. For information only."),
            BetsPlan.lines(g.copy(odds = null), null, null, emptyList()).map { it.text })
        assertEquals("Kalshi needs a fresh key on the Pi", BetsPlan.lines(g, null, FeedView(emptyList(), true, false), emptyList()).first { it.key == "b3-note" }.text)
        // Kalshi spells Washington WAS; ESPN WSH.
        val wsh = game("7", "WSH", "TEN")
        assertEquals(41 to 60, BetsPlan.winPrices(FeedView(listOf(BetRow("KXNFLGAME-26DEC06WASTEN-WAS", "", "", 0, null, 41, "quote", ""),
            BetRow("KXNFLGAME-26DEC06WASTEN-TEN", "", "", 0, null, 60, "quote", "")), false, false), wsh))
    }

    @Test fun betEventsSettledAndScored() {
        val open = listOf(BetRow("KXNFLGAME-26DEC06CINCLE-CIN", "", "yes", 4, 40, 55, "active", ""), BetRow("KXNFLGAME-26DEC06CINCLE-CLE", "", "no", 2, 40, 55, "active", ""))
        val before = mapOf("9" to liveCin.copy(away = t("CIN", "10")))
        assertEquals(listOf("Bet: Yes CIN now ahead, CIN 17 to CLE 10", "Bet: No CLE now ahead, CLE 10 to CIN 17"), BetEvents.scored(before, listOf(liveCin), open))
        assertTrue(BetEvents.scored(mapOf("9" to liveCin), listOf(liveCin), open).isEmpty()) // no change
        assertTrue(BetEvents.scored(emptyMap(), listOf(liveCin), open).isEmpty())          // no baseline
        assertEquals(listOf("Bet: Yes CIN now level, CIN 17 to CLE 17"),
            BetEvents.scored(mapOf("9" to liveCin), listOf(liveCin.copy(home = t("CLE", "17"))), open.take(1)))
        val p = FeedView(listOf(BetRow("KXNFLGAME-26DEC06MIADEN-DEN", "", "yes", 3, 50, 50, "active", ""),
            BetRow("KXNFLGAME-26DEC06SEAKC-KC", "", "no", 1, 50, 50, "active", "")), false, false)
        val n = FeedView(listOf(BetRow("KXNFLGAME-26DEC06MIADEN-DEN", "", "yes", 3, 50, null, "settled", "yes"),
            BetRow("KXNFLGAME-26DEC06SEAKC-KC", "", "no", 1, 50, null, "settled", "yes")), false, false)
        assertEquals(listOf("Won: Yes DEN", "Lost: No KC"), BetEvents.settled(p, n))
        assertTrue(BetEvents.settled(n, n).isEmpty())
        assertTrue(BetEvents.settled(null, n).isEmpty())
        // Review A 1: an old settlement that was never open in the last snapshot is never announced.
        assertTrue(BetEvents.settled(FeedView(emptyList(), false, false), n).isEmpty())
    }

    // ------------------------------------------------------------------ game to game

    private fun stop(g: Game, mine: Boolean = false, vararg feeds: String) = GameStop(g, Channel("c" + g.id, "Ch ${g.id}", "c", null), setOf("c" + g.id) + feeds, mine)

    @Test fun gameOrderTeamsThenBetsThenFantasyThenClosestAndLatest() {
        val mine = stop(game("1", "MIA", "DEN", a = "0", h = "21"), mine = true)
        val bet = stop(game("2", "CIN", "CLE", a = "3", h = "24"))
        val fan = stop(game("3", "SEA", "KC", a = "0", h = "14"))
        val close = stop(game("4", "AAA", "BBB", a = "10", h = "10", period = 1, clock = "5:00"))
        val closeLater = stop(game("5", "CCC", "DDD", a = "13", h = "13", period = 4, clock = "2:00"))
        val wide = stop(game("6", "EEE", "FFF", a = "0", h = "28"))
        val order = GameZap.order(listOf(wide, close, fan, closeLater, bet, mine), listOf("KXNFLGAME-26DEC06CINCLE-CIN", "KXOTHER-1"), setOf("KC"))
        assertEquals(listOf("1", "2", "3", "5", "4", "6"), order.map { it.game!!.id })
        // The ring keeps live games only, one stop per game.
        val ch = Channel("x", "NFL SAMPLE", "c", null)
        fun card(g: Game, m: Boolean) = SportsCard(g, listOf(SportsItem(ch.copy(streamId = "f" + g.id), SportTag.NFL, "", 0, 0, true, m, null)))
        val ring = GameZap.ring(listOf(card(game("8", "AAA", "BBB", state = "pre"), true), card(game("9", "CCC", "DDD"), false), card(game("9", "CCC", "DDD"), false)), { it.best.channel })
        assertEquals(listOf("9"), ring.map { it.game!!.id })
        assertEquals(listOf("nfl:1", "nfl:2", "nfl:1#2", "nfl:1#3"), me.proctor.shieldplayer.ui.OtherGamesKeys.of(listOf("nfl:1", "nfl:2", "nfl:1", "nfl:1")))
        // Their team's game leads even when the card didn't know it (a team channel with no guide entry).
        val two = GameZap.ring(listOf(card(game("9", "CCC", "DDD", a = "0", h = "0"), false), card(game("7", "EEE", "FFF", a = "0", h = "30"), false)), { it.best.channel },
            myTeam = { it.home.abbr == "FFF" })
        assertEquals(listOf("7", "9"), two.map { it.game!!.id })
    }

    @Test fun upDownStepGamesInZapDirectionWrappingAndReversed() {
        val r = listOf(stop(game("1", "A1", "B1")), stop(game("2", "A2", "B2"), false, "alt2"), stop(game("3", "A3", "B3")))
        // Up is next (as Channel Up), Down previous; zap_reversed flips both, like zapping.
        assertEquals(1, GameZap.delta(up = true, reversed = false)); assertEquals(-1, GameZap.delta(up = false, reversed = false))
        assertEquals(-1, GameZap.delta(up = true, reversed = true)); assertEquals(1, GameZap.delta(up = false, reversed = true))
        assertEquals(1, GameZap.step(r, "c1", 1)); assertEquals(0, GameZap.step(r, "c3", 1)); assertEquals(2, GameZap.step(r, "c1", -1))
        assertEquals(2, GameZap.step(r, "alt2", 1)) // any feed of the game counts as that game
        assertEquals(2, GameZap.step(r, "c1", GameZap.delta(up = true, reversed = true)))
        assertNull(GameZap.step(r.take(1), "c1", 1))
        assertNull(GameZap.step(r, "news", 1))
        // Only from a game row, and only on a live game's channel; anything else zaps as before.
        assertTrue(GameZap.active(true, r, "c2")); assertFalse(GameZap.active(true, r, "news")); assertFalse(GameZap.active(false, r, "c2"))
        assertTrue(GameZap.fromGameRow("sports:now")); assertTrue(GameZap.fromGameRow("home:teams")); assertTrue(GameZap.fromGameRow("live:teams"))
        assertTrue(GameZap.fromGameRow(GameZap.ROW)); assertFalse(GameZap.fromGameRow("guide")); assertFalse(GameZap.fromGameRow("home:favorites"))
        // The landing toast, spoiler-safe.
        val g = game("1", "MIA", "DEN", a = "7", h = "10")
        assertEquals("MIA 7 at DEN 10  \u00B7  Q2", GameZap.toast(stop(g), GameZap.shownScore(g)))
        assertEquals("MIA at DEN  \u00B7  Live", GameZap.toast(stop(g), null))
        assertEquals("Halftime", GameZap.shortPeriod(g.copy(detail = "Halftime")))
        assertEquals("P3", GameZap.shortPeriod(g.copy(league = League.NHL, period = 3, detail = "5:00 - 3rd")))
        assertEquals("OT", GameZap.shortPeriod(g.copy(period = 5, detail = "OT")))
    }

    // ------------------------------------------------------------------ Full focus: the strip, and Back

    @Test fun downFocusesTheStripLeftRightFlipPagesBackReturnsToVideo() {
        val v = FullFocus.S(FullFocus.Zone.VIDEO)
        val (s1, e1) = FullFocus.press(v, FullFocus.Key.DOWN, 0, 0)
        assertEquals(FullFocus.Zone.STRIP, s1.zone); assertEquals(FullFocus.Effect.NONE, e1)
        assertEquals(FullFocus.Effect.PAGE_ON, FullFocus.press(s1, FullFocus.Key.RIGHT, 0, 0).second)
        assertEquals(FullFocus.Effect.PAGE_BACK, FullFocus.press(s1, FullFocus.Key.LEFT, 0, 0).second)
        assertEquals(FullFocus.Zone.STRIP, FullFocus.press(s1, FullFocus.Key.LEFT, 0, 0).first.zone)
        assertEquals(FullFocus.Zone.VIDEO to FullFocus.Effect.TO_VIDEO, FullFocus.press(s1, FullFocus.Key.UP, 0, 0).let { it.first.zone to it.second })
        assertEquals(FullFocus.Effect.PASS, FullFocus.press(s1, FullFocus.Key.OTHER, 0, 0).second) // channel keys stay the player's
        assertEquals(FullFocus.Effect.TOGGLE_STYLE, FullFocus.press(s1, FullFocus.Key.MENU, 0, 0).second)
        // Layered Back: strip -> video -> closed. Never leaves the game.
        assertEquals(CompanionFocus.BackStep.TO_VIDEO, CompanionBack.step(true, true, true, CompanionFocus.Zone.TABS, FullFocus.Zone.STRIP))
        assertEquals(CompanionFocus.BackStep.CLOSE, CompanionBack.step(true, true, true, CompanionFocus.Zone.TABS, FullFocus.Zone.VIDEO))
        assertEquals(CompanionFocus.BackStep.CLOSE, CompanionBack.step(true, false, true, CompanionFocus.Zone.TABS, FullFocus.Zone.STRIP)) // just opened
        // The other ways in are unchanged.
        assertEquals(FullFocus.Zone.LEFT, FullFocus.press(v, FullFocus.Key.LEFT, 0, 0).first.zone)
        assertEquals(FullFocus.Zone.TOP, FullFocus.press(v, FullFocus.Key.UP, 0, 0).first.zone)
        // Top bar: Other games and Show are its last two actions, reachable with Right.
        var top = FullFocus.S(FullFocus.Zone.TOP)
        repeat(10) { top = FullFocus.press(top, FullFocus.Key.RIGHT, 0, 0).first }
        assertEquals(FullFocus.Action.SIDE, FullFocus.Action.entries[top.action])
        assertEquals(FullFocus.Action.GAMES, FullFocus.Action.entries[top.action - 1])
        assertEquals(FullSide.BETS, FullSide.STATS.next(fantasy = false, Betting.LINES)); assertEquals(FullSide.FANTASY, FullSide.STATS.next(fantasy = true, Betting.LINES))
        assertEquals(FullSide.STATS, FullSide.BETS.next(true, Betting.LINES))
    }

    @Test fun rightColumnListFitsWholeLinesAt16sp() {
        assertEquals(1, FullLayout.linesFor("short", 157f))
        assertEquals(4, FullLayout.linesFor("QB Q. Sample  12.4\nDEN  \u00B7  on screen", 157f)) // generous: a wrap never cuts
        assertEquals(3, FullLayout.linesFor("x".repeat(40), 157f))
        val lines = List(30) { 2 }
        val n = FullLayout.sideFit(540f, lines, 0)
        assertTrue(n in 8..11)
        assertEquals(0, FullLayout.sideFit(540f, lines, 30))
        assertTrue(n * 2 * FullLayout.SIDE_LINE_DP + n * FullLayout.SIDE_GAP_DP <= 540f - 2 * FullLayout.PAD_DP - FullLayout.HEADER_DP - FullLayout.TITLE_DP)
    }

    // ------------------------------------------------------------------ the feed rows

    @Test fun opponentRowsAndInjuryStatusParse() {
        val v = FeedParse.fantasy(mapOf("data" to mapOf("rows" to listOf(
            mapOf("player" to "Mine One", "pro_team" to "DEN", "position" to "QB", "slot" to "QB", "projected" to 17.2, "actual" to 14.36, "game_id" to "QUESTIONABLE"),
            mapOf("player" to "Theirs One", "pro_team" to "", "position" to "RB", "slot" to "opp:RB", "projected" to 9.0, "actual" to 3.0, "game_id" to null),
            mapOf("player" to "Odd", "pro_team" to "KC", "position" to "WR", "slot" to "WR", "game_id" to "<b>bad</b>")), "error" to null)))!!
        assertEquals(listOf(false, true, false), v.rows.map { it.opp })
        assertEquals(listOf("QB", "RB", "WR"), v.rows.map { it.slot })
        assertEquals(listOf("QUESTIONABLE", null, null), v.rows.map { it.status })
        val g = game("1", "MIA", "DEN")
        assertEquals(listOf("Mine One"), FeedParse.fantasyFor(v, g).map { it.player })
        assertFalse(FantasyRow("a", "", "", "Bench", null, null).starter)
        assertNotNull(v.rows[0])
    }

    // ------------------------------------------------------------------ 1.24: your players in this game

    @Test fun stripNamesYourStartersInThisGame() {
        val g = game("g1", "PIT", "HOU")
        val v = view(listOf(row("Sample Catcher", "PIT", "WR", "WR", 9.8, 8.7), row("Bench Guy", "HOU", "RB", "Bench", 5.0, 3.0),
            row("Elsewhere Back", "TB", "RB", "RB", 22.0, 20.8), row("Their Back", "", "RB", "RB", 13.9, 4.6, opp = true)))
        val s = StripText.of(g, v, null)
        assertEquals("In game: S. Catcher 8.7", s.line3)
        assertEquals(false, s.line3Accent)
    }

    // ------------------------------------------------------------------ 1.26: the opponent's players in this game

    @Test fun stripNamesBothSidesInThisGame() {
        val g = game("g1", "PIT", "HOU")
        val v = view(listOf(row("Sample Catcher", "PIT", "WR", "WR", 9.8, 8.7), row("Sample Kicker", "HOU", "K", "K", 8.0, 4.0),
            row("Third Mine", "PIT", "TE", "TE", 6.0, 2.0), row("Their Back", "HOU", "RB", "RB", 13.9, 12.4, opp = true),
            row("Their Wideout", "PIT", "WR", "WR", 10.0, 3.1, opp = true), row("Their Elsewhere", "KC", "QB", "QB", 20.0, 18.0, opp = true)))
        assertEquals("In game: S. Catcher 8.7, S. Kicker 4.0  \u00B7  Theirs: T. Back 12.4, T. Wideout 3.1", StripText.of(g, v, null).line3)
    }

    @Test fun stripNamesOnlyTheirsWhenYouHaveNobodyHere() {
        val g = game("g1", "PIT", "HOU")
        val v = view(listOf(row("Elsewhere Back", "TB", "RB", "RB", 22.0, 20.8), row("Their Back", "HOU", "RB", "RB", 13.9, 12.4, opp = true)))
        assertEquals("In game, theirs: T. Back 12.4", StripText.of(g, v, null).line3)
    }

    @Test fun opponentRowsWithoutATeamNeverShow() {
        // An older hub blanks the opponent's pro team: nobody of theirs is named, and yours still are.
        val g = game("g1", "PIT", "HOU")
        val v = view(listOf(row("Sample Catcher", "PIT", "WR", "WR", 9.8, 8.7), row("Their Back", "", "RB", "RB", 13.9, 12.4, opp = true)))
        assertEquals("In game: S. Catcher 8.7", StripText.of(g, v, null).line3)
        assertTrue(FeedParse.opponentFor(v, g).isEmpty())
    }

    @Test fun panelListsTheOpponentInThisGameAfterYours() {
        val g = game("g1", "PIT", "HOU")
        val v = view(listOf(row("Sample Catcher", "PIT", "WR", "WR", 9.8, 8.7), row("Their Back", "HOU", "RB", "RB", 13.9, 12.4, opp = true),
            row("Their Bench", "HOU", "WR", "Bench", 3.0, 0.0, opp = true)))
        val lines = FantasyLines.of(v, listOf(g), g, null, java.util.TimeZone.getTimeZone("America/Denver"))
        val i = lines.indexOfFirst { it.key == "fa-opp" }
        assertEquals("Sample Rivals in this game", lines[i].text)
        assertEquals("RB T. Back  12.4", lines[i + 1].text)
        assertEquals("HOU  \u00B7  proj 13.9", lines[i + 1].sub)
        assertEquals(i + 2, lines.size)
        assertTrue(lines.indexOfFirst { it.text.contains("S. Catcher") } < i)
    }

    @Test fun aScoringPlayStillWinsTheLine() {
        val g = game("g1", "PIT", "HOU")
        val v = view(listOf(row("Sample Catcher", "PIT", "WR", "WR", 9.8, 8.7)))
        assertEquals("Your S. Catcher +6.0", StripText.of(g, v, "Your S. Catcher +6.0").line3)
    }

    @Test fun noLineBeforeKickoffOrWithoutYourPlayers() {
        val v = view(listOf(row("Sample Catcher", "PIT", "WR", "WR", 9.8, null)))
        assertNull(StripText.of(game("g1", "PIT", "HOU", state = "pre", detail = "8:20 PM"), v, null).line3)
        assertNull(StripText.of(game("g2", "MIA", "DEN"), v, null).line3)
    }

    // ------------------------------------------------------------------ 1.24: chance to win

    @Test fun winChanceFromTonightsNumbers() {
        // 2026-12-06 PIT at HOU, late 2nd quarter: 125.6 to 83.4, projected 130.5 to 115.3.
        assertEquals(86, Lineup.winChance(Matchup(14, 125.6, 130.5, "Sample Rivals", 83.4, 115.3)))
    }

    @Test fun winChanceEdges() {
        assertEquals(50, Lineup.winChance(Matchup(14, 0.0, 110.0, "Sample Rivals", 0.0, 110.0)))
        assertEquals(100, Lineup.winChance(Matchup(14, 120.0, 120.0, "Sample Rivals", 100.0, 100.0)))
        assertEquals(0, Lineup.winChance(Matchup(14, 90.0, 90.0, "Sample Rivals", 100.0, 100.0)))
        assertEquals(null, Lineup.winChance(Matchup(14, 90.0, 90.0, "", null, null)))
        val early = Lineup.winChance(Matchup(14, 0.0, 120.0, "Sample Rivals", 0.0, 110.0))!!
        assert(early in 55..70) { "a 10 point edge at kickoff is a modest favorite, got $early" }
    }

    @Test fun espnsChanceWinsOverOurEstimate() {
        assertEquals("90% to win  \u00B7  proj 130.5 to 115.3", Lineup.projectionLine(Matchup(14, 125.6, 130.5, "Sample Rivals", 83.4, 115.3, winProb = 90)))
        val mu = FeedParse.fantasy(mapOf("data" to mapOf("rows" to emptyList<Any>(), "matchup" to mapOf("period" to 13, "score" to 1.0, "projected" to 2.0,
            "opp_name" to "x", "opp_score" to 1.0, "opp_projected" to 2.0, "win_prob" to 90))))?.matchup
        assertEquals(90, mu?.winProb)
    }

    @Test fun projectionLineLeadsWithTheChance() {
        assertEquals("86% to win  \u00B7  proj 130.5 to 115.3", Lineup.projectionLine(Matchup(14, 125.6, 130.5, "Sample Rivals", 83.4, 115.3)))
    }
}
