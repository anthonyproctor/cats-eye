package me.proctor.shieldplayer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 1.21 basic-remote audit (docs/design/spec.md): the two actions that were Menu only now have a D-pad / OK path.
 * Source checks, like LivingRoomFixesTest: the audit table names these exact paths.
 */
class BasicRemoteAuditTest {
    private fun src(name: String) = listOf(File("src/main/java/me/proctor/shieldplayer/ui"), File("app/src/main/java/me/proctor/shieldplayer/ui")).first { it.isDirectory }.resolve(name).readText()

    /** Browse: View options (sort, card size, grid) from Hold OK on a card, not only Menu; not offered on Sports. */
    @Test fun viewOptionsFromHoldOk() {
        val b = src("Browse.kt")
        assertTrue("the card options offer the View panel", b.contains("\"Jump to a row, view\\u2026\" to { onDismiss(); state.viewOptionsAsk = true }"))
        assertTrue("only on rows screens, not Sports Now (review 1.21 S2)", b.contains("if (tabHere != null && tabHere != Tab.SPORTS) actions += \"Jump to a row, view"))
        assertTrue("Browse opens the View panel on the ask", b.contains("if (state.viewOptionsAsk) { state.viewOptionsAsk = false; viewPanel = true }"))
    }

    /** Review 1.21 S2: a pending ask never outlives its screen (the panel can't open by itself later). */
    @Test fun askDroppedOnScreenChange() {
        val a = File(listOf(File("src/main/java/me/proctor/shieldplayer"), File("app/src/main/java/me/proctor/shieldplayer")).first { it.isDirectory }, "AppState.kt").readText()
        // 1.45: leaving Bring your favorites, whichever way, drops it (and its phone page) too.
        val setter = a.substringAfter("set(v) { if (v != screenState) {").substringBefore("    /**").replace(Regex("//.*"), "").replace(Regex("\\s+"), " ").trim()
        assertEquals("rowJump = false; viewOptionsAsk = false; closePregame() if (v !is Screen.Profiles) profilesBack = null if (v !is Screen.BringFavorites && v !is Screen.FirstRun) closeBring() } val played = isPlayer(screenState); screenState = v if (played && !isPlayer(v)) guide.check() }", setter)
    }

    /** Classic details pages: Hold OK on an episode opens its watched menu on the OK key-up (review 1.21 B2). */
    @Test fun classicEpisodeMenuFromHoldOk() {
        val d = src("DetailScreens.kt")
        assertTrue(d.contains("onHold = { m.state.runAfterOkUp { m.menuFor = ep } }"))
        assertTrue(d.contains("onLongClick = onHold,"))
        assertTrue("never the bare menu under the finger", !d.contains("onLongClick = onMenu"))
    }

    /**
     * 1.22.2 (owner: the side list that pops out on Left "doesnt match our astetic"): Left on a row's first card no longer
     * opens the row jump list; it stays put (the key is used up). Jump to a row stays reachable with OK alone: Hold OK on
     * a card > "Jump to a row, view…" > "Jump to a row" (and the Menu key).
     */
    @Test fun leftOnFirstCardStaysPutAndJumpStaysReachable() {
        val b = src("Browse.kt")
        assertTrue("Left on the first card no longer opens the jump list", !b.contains("Key.DirectionLeft) { state.rowJump = true; true }"))
        assertTrue("Left on the first card is used up (focus never escapes sideways)", b.contains("ev.key == androidx.compose.ui.input.key.Key.DirectionLeft } else m }"))
        assertTrue("the View panel's Jump to a row opens the list", b.contains("onJump = { viewPanel = false; state.rowJump = true }"))
        val l = src("LayoutUi.kt")
        assertTrue("the View panel lists Jump to a row first", l.contains("if (onJump != null) QuietItem(\"Jump to a row\", onClick = onJump"))
    }

    /** 1.22.2 (simpler hero): Episodes / Details and My List left the hero; Hold OK on its Play opens the card menu, which has both. */
    @Test fun heroActionsFromHoldOk() {
        val lp = src("looks/LookParts.kt")
        assertTrue("Hold OK on the hero's Play opens the options", lp.contains("onLongClick = options?.let { o -> { state.runAfterOkUp { o(tile, HERO_ROW) } } })"))
        val b = src("Browse.kt")
        assertTrue("Details is in the menu", b.contains("actions += \"Details\" to { onDismiss(); state.openDetails(tile) }"))
        assertTrue("My Movies is in the menu", b.contains("\"Remove from My Movies\" else \"Add to My Movies\""))
        assertTrue("My Shows is in the menu", b.contains("\"Remove from My Shows\" else \"Add to My Shows\""))
    }

    /** 1.22.2 (fewer tabs): the Guide and Sports Now are one OK each from the top of Live. */
    @Test fun liveViewsWithOk() {
        val b = src("Browse.kt")
        assertTrue(b.contains("Segment(\"Guide\", false) { state.openGuide(Screen.Browse(Tab.LIVE), null) }"))
        assertTrue(b.contains("Segment(\"Sports\", current == Tab.SPORTS) { if (current != Tab.SPORTS) state.openSports(Screen.Browse(Tab.LIVE)) }"))
        // Review B-S8: the sports rows end in a card into Sports Now.
        assertTrue(b.contains("if (row.id in SPORTS_ROWS) item(key = \"sports:all\") { AllSportsCard(onFocused = { ui.onAllSports = true }) { state.openSports(state.screen) } }"))
        assertTrue("Live shows the switch", b.contains("if (tab == Tab.LIVE && shell != null) LiveViewSwitch(state, Tab.LIVE)"))
        assertTrue("Sports Now shows it too", src("SportsNowScreen.kt").contains("LiveViewSwitch(state, Tab.SPORTS)"))
    }
}
