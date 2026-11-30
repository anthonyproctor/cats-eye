package me.proctor.shieldplayer

import me.proctor.shieldplayer.ui.LoadWords
import me.proctor.shieldplayer.ui.NumberEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Regression tests for docs/reviews/livingroom-1.16.3.md items fixed in 1.17 integration. */
class LivingRoomFixesTest {
    private fun src(name: String) = listOf(File("src/main/java/me/proctor/shieldplayer/ui"), File("app/src/main/java/me/proctor/shieldplayer/ui")).first { it.isDirectory }.resolve(name).readText()

    /** #6: 2-1-6 at about a press a second must be one number. */
    @Test fun numberEntryWaitsLongEnoughForAPressASecond() {
        assertTrue(NumberEntry.waitMs(1) >= 2_000); assertTrue(NumberEntry.waitMs(2) >= 2_000); assertTrue(NumberEntry.waitMs(3) >= 2_000)
        assertEquals(500L, NumberEntry.waitMs(4))
        assertTrue("OK commits a typed number", src("PlayerScreen.kt").contains("numberBuffer.isNotEmpty() && !longPressHandled -> { val n = numberBuffer.toIntOrNull()"))
    }

    /** #10: the live Hold OK menu keeps one order; conditional items come after the fixed ones. */
    @Test fun liveOptionsHaveAStableOrder() {
        val p = src("PlayerScreen.kt")
        val companion = p.indexOf("\"\\u2691  Game Companion\"")
        val tools = p.indexOf("extras += \"Channel tools\\u2026\"")
        val last = p.indexOf("Last channel\${pc.number")
        val start = p.indexOf("\"\\u21BA  Start over\"")
        assertTrue(companion in 0 until tools); assertTrue("Last channel after the fixed items", last > tools); assertTrue(start > tools)
    }

    /** #9: OK on Continue Watching plays in every Look, also under a service chip and in grid or list view. */
    @Test fun continueWatchingOkPlaysEverywhere() {
        assertTrue(Looks.playsOnOk(AppState.CONTINUE))
        assertTrue("service-filtered row", Looks.playsOnOk("svc:netflix:ORIGINALS:${AppState.CONTINUE}"))
        assertTrue(Looks.playsOnOk("svc:max:ALL:${AppState.NEW_EPISODES}"))
        assertEquals(false, Looks.playsOnOk("svc:netflix:ALL:vcat:12"))
        assertEquals(false, Looks.playsOnOk("vcat:continue"))
        val b = src("Browse.kt")
        assertTrue("grid/list view plays too", b.contains("GridOrList(state, shown, view, onOpen = { tl, r -> if (me.proctor.shieldplayer.Looks.playsOnOk(r.id)) state.playNow(tl, r)"))
        assertTrue("row cards", b.contains("val ok = { if (me.proctor.shieldplayer.Looks.playsOnOk(row.id)) state.playNow(tile, row)"))
        // Every Look's row cards (poster, Pills' widened poster, Cinematic and Rail landscape) take that same ok.
        assertTrue(b.contains("LandscapeCard(state, tile, isNew = row.id == AppState.NEW_EPISODES, onClick = ok"))
        assertTrue("movie and show posters, featured, landscape", Regex("""onClick = ok\b""").findAll(b).count() >= 4)
    }

    /** #9: the show page keeps focus on Play/Resume when episodes finish loading (it fell to My Shows). */
    @Test fun showPageFocusStaysOnThePrimaryPill() {
        val shell = src("looks/LookShell.kt"); val classic = src("DetailScreens.kt")
        assertTrue(shell.contains("PrimaryPill(p?.first ?: m.loadingLabel"))
        assertTrue(!shell.contains("else GhostPill(m.loadingLabel"))
        assertTrue(classic.contains("PillButton(p?.let { \"\\u25B6  \" + it.first } ?: m.loadingLabel"))
        assertTrue("first pill not clipped", classic.contains(".horizontalScroll(androidx.compose.foundation.rememberScrollState()).padding(horizontal = 10.dp"))
    }

    /** #23: the saved-catalog start no longer says "Only the first time". */
    @Test fun coldStartFromTheSavedCatalogSaysSo() {
        assertNull(LoadWords.footer(null))
        assertEquals("Opening your saved catalog…", LoadWords.stage(null))
        assertEquals(LoadWords.FIRST_TIME, LoadWords.footer(LoadProgress("Movies", 0.4f)))
    }
}

class NavEntryTest {
    /** #13: every way into the top nav or rail from the rows lands on the current tab. */
    @Test fun everyNavEntersOnTheCurrentTab() {
        val b = listOf(File("src/main/java/me/proctor/shieldplayer/ui/Browse.kt"), File("app/src/main/java/me/proctor/shieldplayer/ui/Browse.kt")).first { it.isFile }.readText()
        val calls = Regex("""(shell!?!?\.Nav\(state, tab, barFocus,[^\n]*|TopBar\(state, tab, firstFocus = barFocus[^\n]*)""").findAll(b).map { it.value }.toList()
        assertTrue(calls.size >= 3)
        for (c in calls) assertTrue(c, c.contains("enterOnCurrentTab(barFocus)"))
    }
}
