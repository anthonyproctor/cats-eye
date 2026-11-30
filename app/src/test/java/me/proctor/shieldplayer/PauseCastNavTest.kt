package me.proctor.shieldplayer

import me.proctor.shieldplayer.ui.PauseCastNav
import me.proctor.shieldplayer.ui.PauseCastNav.Target
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Owner bug (1.17): "see all these faces of the actors below but can't click down". Down reaches the cast row. */
class PauseCastNavTest {
    @Test fun downFromTheControlsGoesIntoTheCastRowWhenPaused() {
        assertEquals(Target.CAST, PauseCastNav.downFromControls(episode = false, paused = true, hasCast = true))
        assertEquals(Target.PICKER, PauseCastNav.downFromControls(episode = false, paused = false, hasCast = true)) // playing: no row
        assertEquals(Target.PICKER, PauseCastNav.downFromControls(episode = false, paused = true, hasCast = false))
        // Episodes: controls, then the episodes row, then the cast row; the tray when there's no cast row.
        assertEquals(Target.EPISODES, PauseCastNav.downFromControls(episode = true, paused = true, hasCast = true))
        assertEquals(Target.CAST, PauseCastNav.downFromEpisodes(paused = true, hasCast = true))
        assertEquals(Target.TRAY, PauseCastNav.downFromEpisodes(paused = false, hasCast = true))
        assertEquals("Cast ↓", PauseCastNav.HINT)
    }

    @Test fun theRowIsDrawnUnderTheControlsAndLeftWithUp() {
        val root = listOf(File("src/main/java/me/proctor/shieldplayer/ui"), File("app/src/main/java/me/proctor/shieldplayer/ui")).first { it.isDirectory }
        val vod = File(root, "VodPlayerScreen.kt").readText()
        assertTrue("the cast row comes after the scrub bar", vod.indexOf("PauseCastRow(") > vod.indexOf("ScrubBar(position"))
        val cast = File(root, "PlayerCast.kt").readText()
        assertTrue("Up (not Down) leaves the row", cast.contains("ev.key == Key.DirectionUp || ev.key == Key.Back)) { onLeave()"))
    }
}
