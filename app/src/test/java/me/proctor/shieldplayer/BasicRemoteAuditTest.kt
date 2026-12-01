package me.proctor.shieldplayer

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
        assertTrue(a.contains("set(v) { if (v != screenState) { rowJump = false; viewOptionsAsk = false }; screenState = v }"))
    }

    /** Classic details pages: Hold OK on an episode opens its watched menu on the OK key-up (review 1.21 B2). */
    @Test fun classicEpisodeMenuFromHoldOk() {
        val d = src("DetailScreens.kt")
        assertTrue(d.contains("onHold = { m.state.runAfterOkUp { m.menuFor = ep } }"))
        assertTrue(d.contains("onLongClick = onHold,"))
        assertTrue("never the bare menu under the finger", !d.contains("onLongClick = onMenu"))
    }
}
