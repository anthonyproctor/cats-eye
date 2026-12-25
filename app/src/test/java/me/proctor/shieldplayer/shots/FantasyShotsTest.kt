package me.proctor.shieldplayer.shots

import me.proctor.shieldplayer.DemoFantasy
import me.proctor.shieldplayer.Screen
import me.proctor.shieldplayer.Tab
import me.proctor.shieldplayer.ui.UiProbe
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * 1.34: the Fantasy tile and page on the made-up demo week (DemoFantasy: the hub's golden fixture, mid-game), measured
 * against the spec's size targets (docs/design/spec.md "1.34") on the 960 x 540 dp canvas (2 px per dp here). Split
 * into small classes: each class gets its own JVM (forkEvery), and a long one let one harness's state reach the next.
 */
abstract class FantasyShotsBase {
    protected fun dp(px: Float) = px / 2f
    protected fun box(name: String) = assertNotNull("$name on screen", UiProbe.boxes[name]).let { UiProbe.boxes[name]!! }
    protected fun near(what: String, want: Float, got: Float, tol: Float = 1.5f) = assertTrue("$what: want $want dp, got $got dp", kotlin.math.abs(want - got) <= tol)

    @After fun reset() { DemoFantasy.mode = null }

    protected fun harness(mode: String? = null): ShotHarness {
        DemoFantasy.mode = mode
        UiProbe.boxes.clear()
        val h = ShotHarness()
        h.dirOverride = File(File(System.getProperty("catseye.previews") ?: "build/previews/1.17").parentFile, "1.34")
        return h
    }

    protected fun openPage(h: ShotHarness, shot: String) {
        h.state.fantasyKick(); h.settle(3_000) { h.state.fantasy != null }
        assertNotNull("the demo week loads", h.state.fantasy)
        // A harness can still be finishing its sign-in from a saved catalog: open the page from Browse only.
        h.settle(20_000) { h.state.screen is Screen.Browse }
        h.state.openFantasy(); h.settle(2_500)
        h.shot(shot) // the probes fill on the captured frame
    }

    protected fun focused(name: String) = UiProbe.focused[name] == true

}

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w960dp-h540dp-land-xhdpi")
class FantasyShotsTest : FantasyShotsBase() {
    @Test fun tileFirstInLeaguesRowAtTargetSize() {
        val h = harness()
        h.state.go(Tab.LIVE); h.settle(2_000)
        h.state.fantasyKick(); h.settle(3_000) { h.state.fantasy != null }
        h.shot("fantasy_tile_live")
        val b = box("fantasy:tile")
        near("tile width", 250f, dp(b.width)); near("tile height", 115f, dp(b.height))
        val league = UiProbe.boxes.entries.filter { it.key.startsWith("league:") }.minByOrNull { it.value.left }
        if (league != null) assertTrue("Fantasy is first in the row", b.left < league.value.left)
    }


    @Test fun matchupPageMidGame() {
        val h = harness()
        openPage(h, "fantasy_matchup_live")
        val band = box("fantasy:band")
        near("band height", 88f, dp(band.height)); near("band width", 880f, dp(band.width))
        near("header height", 44f, dp(box("fantasy:header").height))
        near("lineup row height", 56f, dp(box("fantasy:row:0").height))
        near("slot chip width", 80f, dp(box("fantasy:chip:0").width))
        val face = box("fantasy:face:9200010")
        near("headshot", 44f, dp(face.width)); near("headshot", 44f, dp(face.height))
        assertTrue("six lineup rows fit on screen", dp(box("fantasy:row:5").bottom) <= 540f)
        assertNull("no banner while current", UiProbe.boxes["fantasy:banner"])
        // Down into the lineup: focus lands on a player; Right crosses to the opponent; Back returns to Live.
        h.press(android.view.KeyEvent.KEYCODE_DPAD_DOWN); h.settle(500)
        h.shot("fantasy_matchup_focus", settleMs = 1_000)
        h.press(android.view.KeyEvent.KEYCODE_BACK); h.settle(800)
        assertTrue("Back returns to Live", h.state.screen is Screen.Browse)
    }


    @Test fun standingsFitWithoutScrolling() {
        val h = harness()
        openPage(h, "fantasy_matchup_first")
        h.press(android.view.KeyEvent.KEYCODE_DPAD_RIGHT); h.settle(1_000)
        h.shot("fantasy_standings")
        near("standings row", 34f, dp(box("fantasy:stand:0").height))
        assertTrue("the 12th team's row ends at or above 525 dp", dp(box("fantasy:stand:11").bottom) <= 525f)
    }


    @Test fun byeWeekAndAuthStates() {
        val h = harness("bye")
        openPage(h, "fantasy_matchup_bye")
        near("band height on a bye", 88f, dp(box("fantasy:band").height))
        assertNull("no opponent column on a bye", UiProbe.boxes.keys.firstOrNull { it.startsWith("fantasy:cell:opp:") })
        DemoFantasy.mode = "auth"
        h.state.fantasyKick(); h.settle(2_000) { h.state.fantasy?.league?.auth == true }
        assertTrue(h.state.fantasy!!.league.auth)
        h.shot("fantasy_matchup_auth")
        assertNotNull("the auth banner shows", UiProbe.boxes["fantasy:banner"])
    }


    /**
     * The owner (1.34): someone with no hub, no catseye-feeds, a TV off the allow list, or a 403/404 never sees Fantasy:
     * the Leagues row starts with NFL exactly as in 1.31 (no gap, empty tile, spinner or error), and nothing opens the page.
     */
    @Test fun noFeedNoTileLeaguesRowAsIn131() {
        val h = harness("none")
        h.state.go(Tab.LIVE); h.settle(1_500)
        h.state.fantasyKick(); h.settle(2_000)
        assertNull(h.state.fantasy)
        val row = h.state.withSports(Tab.LIVE, emptyList()).first { it.id == me.proctor.shieldplayer.AppState.LEAGUES }
        assertEquals("the row is 1.31's leagues, NFL first", h.state.sched.leagues.map { it.key }, row.cards)
        assertEquals("nfl", row.cards.first())
        // Bring the row on screen (the Leagues row is under Coming Up) and look.
        UiProbe.boxes.clear()
        h.leaveTouchMode(); h.press(android.view.KeyEvent.KEYCODE_DPAD_DOWN); h.press(android.view.KeyEvent.KEYCODE_DPAD_DOWN)
        h.shot("fantasy_none_leagues_row")
        assertTrue("no Fantasy anywhere on Live", UiProbe.boxes.keys.none { it.startsWith("fantasy") })
        val nfl = UiProbe.boxes.entries.filter { it.key.startsWith("league:") }.minByOrNull { it.value.left }
        if (nfl != null) assertEquals("NFL is the first card", "league:nfl", nfl.key)
        // (No hub, no settings line: FantasyStateTest.settingsLineOnlyWithAHub. This harness TV runs its built-in hub.)
    }

}

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w960dp-h540dp-land-xhdpi")
class FantasyStatesShotsTest : FantasyShotsBase() {
    /** Off season and a week with no game: the tile and the page say so in plain words, never blank. */
    @Test fun offSeasonAndNoGameWeek() {
        val h = harness("off")
        h.state.go(Tab.LIVE); h.settle(1_500)
        h.state.fantasyKick(); h.settle(3_000) { h.state.fantasy != null }
        assertEquals("off", h.state.fantasy!!.league.weekKind)
        h.shot("fantasy_tile_season_over")
        h.state.openFantasy(); h.settle(2_000)
        h.shot("fantasy_page_season_over")
        assertNotNull("season over opens on Standings", UiProbe.boxes["fantasy:stand:0"])
        DemoFantasy.mode = "noweek"
        h.state.screen = Screen.Browse(Tab.LIVE); h.settle(1_000)
        h.state.fantasyKick(); h.settle(2_000) { h.state.fantasy?.league?.weekKind == "none" }
        h.shot("fantasy_tile_no_game")
        h.state.openFantasy(); h.settle(2_000)
        h.shot("fantasy_page_no_game")
    }


    /** Settings > Hub and sync on a TV with a hub (here its built-in one) and no fantasy feed: one quiet line. */
    @Test fun settingsLineWithAHub() {
        val h = harness("none")
        h.state.sync.becomeHub(); h.settle(1_000)
        me.proctor.shieldplayer.SettingsMenu.openOn = me.proctor.shieldplayer.SettingsMenu.Section.HUB
        h.state.screen = Screen.Settings; h.settle(2_000)
        h.shot("fantasy_settings_not_set_up")
        assertNotNull("the line shows with a hub", UiProbe.boxes["fantasy:settings"])
    }


    /** 1.40 (replaces review D6's Standings start): season over opens on Matchup with the final card and final standings. */
    @Test fun seasonOverShowsTheFinalCard() {
        val h = harness("off")
        openPage(h, "fantasy_done_final_card")
        assertNotNull("the final card", UiProbe.boxes["fantasy:final"])
        assertNotNull("the champion line", UiProbe.boxes["fantasy:final:champion"])
        assertNotNull("final standings", UiProbe.boxes["fantasy:stand:0"])
        assertTrue(focused("pillbtn:Matchup"))
    }

    /** 1.40: ESPN rolled the league over: the draft date. */
    @Test fun offSeasonShowsTheDraft() {
        val h = harness("offseason")
        openPage(h, "fantasy_offseason_draft")
        assertNotNull(UiProbe.boxes["fantasy:offseason:line"])
    }

    /** 1.40: Around the league under their matchup; OK opens a game's two lineups, Back returns to theirs. */
    @Test fun aroundTheLeagueOpensAGame() {
        val h = harness("bye")
        openPage(h, "fantasy_bye")
        // 1.40.1 (owner 12/20, on a bye): Around the league leads the page, above their team's header and rows.
        val head = box("fantasy:around:head")
        assertTrue("the header sits right under the band", head.top >= box("fantasy:band").bottom && head.top < box("fantasy:around:0").top)
        assertTrue("the first game is on screen", dp(box("fantasy:around:0").bottom) <= 540f)
        assertNull("no 'below' line on a bye", UiProbe.boxes["fantasy:around:hint"])
        // One Down from the pill: the first game.
        h.press(android.view.KeyEvent.KEYCODE_DPAD_DOWN); h.settle(400)
        h.shot("fantasy_bye_around")
        assertTrue("Down from the pill: the first game", focused("fantasy:around:0"))
        // Down past the games: their team's header, then their own first player.
        val games = h.state.fantasy!!.league.around!!.matchups.size
        UiProbe.focused.clear()
        repeat(games) { h.press(android.view.KeyEvent.KEYCODE_DPAD_DOWN); h.settle(250) }
        h.shot("fantasy_bye_yourteam")
        assertTrue("after the games: their first player", UiProbe.focused.any { (k, v) -> v && k.startsWith("fantasy:cell:me:") })
        val mine = box("fantasy:yourteam")
        val cell = UiProbe.focused.entries.first { it.value && it.key.startsWith("fantasy:cell:me:") }.key
        assertTrue("their team's header is above their first player", mine.bottom <= box(cell).top + 1f)
        UiProbe.focused.clear()
        h.press(android.view.KeyEvent.KEYCODE_DPAD_UP); h.settle(500)
        assertTrue("Up from their team: back in the games", (0 until games).any { focused("fantasy:around:$it") })
        h.press(android.view.KeyEvent.KEYCODE_DPAD_CENTER); h.settle(1_500)
        h.shot("fantasy_around_game_open")
        assertNotNull("the other game's page", UiProbe.boxes["fantasy:other"])
        UiProbe.boxes.clear(); UiProbe.focused.clear() // only what Back does counts
        h.press(android.view.KeyEvent.KEYCODE_BACK); h.settle(1_500)
        h.shot("fantasy_around_back")
        assertTrue("back on their page, on that game", (0..4).any { focused("fantasy:around:$it") })
        assertTrue("not left on the pill", !focused("pillbtn:Matchup"))
        assertTrue(h.state.screen is Screen.Fantasy)
    }


    /** 1.40.1: with a matchup, the line under the band names the list below; Up from their first row reaches it, OK goes there. */
    @Test fun matchupLineLeadsToAroundTheLeague() {
        val h = harness()
        openPage(h, "fantasy_matchup_hint")
        val band = box("fantasy:band")
        val hint = box("fantasy:around:hint")
        assertTrue("the line sits under the band", hint.top >= band.bottom && hint.bottom <= box("fantasy:row:0").top)
        assertNull("their team's header only shows on a bye", UiProbe.boxes["fantasy:yourteam"])
        assertTrue("six lineup rows still fit", dp(box("fantasy:row:5").bottom) <= 540f)
        h.press(android.view.KeyEvent.KEYCODE_DPAD_DOWN); h.settle(400)
        assertTrue("Down from the pill: still their first player", focused("fantasy:cell:me:9200010"))
        h.press(android.view.KeyEvent.KEYCODE_DPAD_UP); h.settle(400)
        assertTrue("Up from their first row: the line", focused("fantasy:around:hint"))
        h.press(android.view.KeyEvent.KEYCODE_DPAD_CENTER); h.settle(1_200)
        h.shot("fantasy_matchup_hint_ok")
        assertTrue("OK: the first game", focused("fantasy:around:0"))
        // Back to the line and Down does the same.
        UiProbe.focused.clear() // a row scrolled away keeps its last "focused" entry; start clean
        for (i in 0 until 30) { if (focused("fantasy:around:hint")) break; h.press(android.view.KeyEvent.KEYCODE_DPAD_UP); h.settle(150) }
        assertTrue("Up through their lineup: the line again", focused("fantasy:around:hint"))
        UiProbe.focused.clear()
        h.press(android.view.KeyEvent.KEYCODE_DPAD_DOWN); h.settle(1_200)
        h.shot("fantasy_matchup_hint_down")
        assertTrue("Down on the line: the first game", focused("fantasy:around:0"))
        // A game opens, and Back returns to it.
        h.press(android.view.KeyEvent.KEYCODE_DPAD_CENTER); h.settle(1_500)
        h.shot("fantasy_matchup_hint_open")
        assertNotNull("the other game's page", UiProbe.boxes["fantasy:other"])
        UiProbe.boxes.clear(); UiProbe.focused.clear() // only what Back does counts
        h.press(android.view.KeyEvent.KEYCODE_BACK); h.settle(1_500)
        h.shot("fantasy_matchup_hint_back")
        assertTrue("back on their page, on that game", focused("fantasy:around:0"))
        assertTrue("not left on the pill", !focused("pillbtn:Matchup"))
        h.shot("fantasy_matchup_hint_back2")
    }

    /** Review D3, D1, D8: the auth page keeps six rows on screen, the list fades at the bottom, the tile has its kicker. */
    @Test fun authKeepsSixRowsAndTheFade() {
        val h = harness("auth")
        openPage(h, "fantasy_auth_six_rows")
        assertNotNull(UiProbe.boxes["fantasy:banner"])
        assertTrue("six lineup rows fit under the auth sentence", dp(box("fantasy:row:5").bottom) <= 540f)
        near("the fade", 40f, dp(box("fantasy:scrim").height))
        assertNotNull("re-review N7: the band says when the scores are from", UiProbe.boxes["fantasy:scores-from"])
        h.state.screen = Screen.Browse(Tab.LIVE); h.settle(1_000)
        h.shot("fantasy_tile_auth", settleMs = 1_000)
        assertNotNull("the tile's FANTASY kicker", UiProbe.boxes["fantasy:tile:kicker"])
    }

}

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w960dp-h540dp-land-xhdpi")
class FantasyKeysTest : FantasyShotsBase() {
    /** Review N5: the page's keys (spec "1.34", Keys). */
    @Test fun pageKeys() {
        val h = harness()
        // Opened from the tile, as on the TV: the tile had focus, so Live remembers it.
        h.state.go(Tab.LIVE); h.settle(1_500)
        h.state.browseUi(Tab.LIVE).focusKey = "live:leagues|fantasy"
        openPage(h, "fantasy_keys_start")
        h.press(android.view.KeyEvent.KEYCODE_DPAD_DOWN); h.settle(400)
        assertTrue("Down from the pill: their first player", focused("fantasy:cell:me:9200010"))
        h.press(android.view.KeyEvent.KEYCODE_DPAD_RIGHT); h.settle(300)
        assertTrue("Right: the opponent's player in that row", focused("fantasy:cell:opp:9200003"))
        h.press(android.view.KeyEvent.KEYCODE_DPAD_RIGHT); h.settle(300)
        assertTrue("Right from the opponent does nothing", focused("fantasy:cell:opp:9200003"))
        h.press(android.view.KeyEvent.KEYCODE_DPAD_LEFT); h.settle(300)
        assertTrue("Left: back to their player", focused("fantasy:cell:me:9200010"))
        h.press(android.view.KeyEvent.KEYCODE_DPAD_DOWN); h.settle(300)
        assertTrue("Down: the next slot", focused("fantasy:cell:me:9200020"))
        h.press(android.view.KeyEvent.KEYCODE_DPAD_LEFT); h.settle(300)
        assertTrue("Left from their column: the pill", focused("pillbtn:Matchup"))
        h.press(android.view.KeyEvent.KEYCODE_BACK); h.settle(1_500)
        assertTrue(h.state.screen is Screen.Browse)
        assertEquals("Back: Live with focus on the Fantasy tile", "live:leagues|fantasy", h.state.browseUi(Tab.LIVE).focusKey)
    }

}

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w960dp-h540dp-land-xhdpi")
class FantasyLifecycleTest : FantasyShotsBase() {
    /** Review S1: nothing polls with the app behind the TV. */
    @Test fun noPollInTheBackground() {
        val h = harness()
        me.proctor.shieldplayer.AppForeground.paused()
        try {
            h.state.fantasyKick(); h.settle(1_500)
            assertNull("a background kick asks nothing", h.state.fantasy)
        } finally { me.proctor.shieldplayer.AppForeground.resumed() }
        h.state.fantasyKick(); h.settle(2_000) { h.state.fantasy != null }
        assertNotNull("in front it polls", h.state.fantasy)
    }


    /** Re-review N5: with no tile and the hub down, polls keep the 5-minute floor (and Settings says it can't reach the hub). */
    @Test fun noTileAndHubDownKeepsTheFloor() {
        val h = harness("down")
        h.state.go(Tab.LIVE); h.settle(1_500)
        h.state.fantasyKick(); h.settle(2_000)
        assertNull(h.state.fantasy)
        assertTrue(h.state.fantasyHubDown)
        val n = DemoFantasy.reads
        repeat(5) { h.state.fantasyTick(); h.settle(200) }
        assertEquals("no extra read within 5 minutes", n, DemoFantasy.reads)
    }

    /** Review N8: a reminder for their team's game uses their team's key, as the league page does. */
    @Test fun reminderUsesHisTeamKey() {
        val h = harness()
        val ctx = h.activity.applicationContext
        val g = me.proctor.shieldplayer.game.FGame("NYJ", "401873112", System.currentTimeMillis() + 3 * 3600_000L, true, "DEN", false)
        me.proctor.shieldplayer.ui.SchedUi.remind(ctx, me.proctor.shieldplayer.game.SportLeague.NFL, g.fixture(), listOf("nfl.den"))
        val r = me.proctor.shieldplayer.ReminderStore.load(ctx).items.first { it.streamId == "game:football/nfl:401873112" }
        assertEquals("nfl.den", r.game)
        assertEquals("DEN at NYJ", r.title)
    }
}

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w960dp-h540dp-land-xhdpi")
class FantasyReturnTest : FantasyShotsBase() {
    /** Review N4: Back from the player lands on the player cell OK was pressed on. */
    @Test fun backFromThePlayerReturnsToTheCell() {
        val h = harness()
        openPage(h, "fantasy_return_start")
        h.press(android.view.KeyEvent.KEYCODE_DPAD_DOWN); h.settle(400) // into the lineup with the remote, as on the TV
        assertTrue(focused("fantasy:cell:me:9200010"))
        val back = h.state.screen
        h.state.fantasyReturn = "opp:9200016" // what OK on a live player records before it tunes
        h.state.screen = Screen.Browse(Tab.LIVE); h.settle(800) // stands in for the player
        h.state.screen = back; h.leaveTouchMode(); h.settle(2_000) // the switch drops Robolectric into touch mode; a TV never is
        h.shot("fantasy_return_to_cell", settleMs = 500)
        // Robolectric gives the window no focus back after a screen switch made in code (nothing is focused, not even the
        // pill fallback), so focus itself is checked on the emulator (OK on a live player, Back). Here: the request was
        // consumed, and a fresh visit from the tile starts clean.
        assertNull(h.state.fantasyReturn)
        h.state.fantasyReturn = "opp:9200016"
        h.state.screen = Screen.Browse(Tab.LIVE); h.settle(500)
        h.state.openFantasy()
        assertNull("a visit from the tile never jumps to an old cell", h.state.fantasyReturn)
    }
}

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w960dp-h540dp-land-xhdpi")
class FantasyLeagueBackTest : FantasyShotsBase() {
    /** Review S2: Back from the NFL league page returns to NFL, not to the Fantasy tile. */
    @Test fun backFromALeaguePageStaysOnThatLeague() {
        val h = harness()
        h.state.go(Tab.LIVE); h.settle(1_500)
        h.state.fantasyKick(); h.settle(3_000) { h.state.fantasy != null }
        h.shot("fantasy_s2_before", settleMs = 1_000)
        h.state.browseUi(Tab.LIVE).focusKey = "live:leagues|nfl"
        h.state.openLeague(me.proctor.shieldplayer.game.SportLeague.NFL); h.settle(1_500)
        h.press(android.view.KeyEvent.KEYCODE_BACK); h.settle(2_500)
        assertTrue(h.state.screen is Screen.Browse)
        assertEquals("focus is back on NFL", "live:leagues|nfl", h.state.browseUi(Tab.LIVE).focusKey)
    }
}
