package me.proctor.shieldplayer

import me.proctor.shieldplayer.game.GameData
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** 1.34 review S1: the app's own resume and pause set [GameData.foreground] for every screen (not only the companion's). */
class AppForegroundTest {
    @Test fun resumeAndPauseFlipIt() {
        AppForeground.paused(); assertFalse(GameData.foreground)
        AppForeground.resumed(); assertTrue(GameData.foreground)
    }

    @Test fun mainActivityCallsThem() {
        val src = listOf(File("src/main/java/me/proctor/shieldplayer/MainActivity.kt"), File("app/src/main/java/me/proctor/shieldplayer/MainActivity.kt")).first { it.exists() }.readText()
        // Re-review N6: the flag before super.onResume (so nothing resumed ticks with it false), then one fantasy read.
        assertTrue(Regex("override fun onResume\\(\\) \\{ AppForeground\\.resumed\\(\\); super\\.onResume\\(\\)").containsMatchIn(src))
        assertTrue(Regex("override fun onResume\\(\\)[^\\n]*state\\.fantasyResumed\\(\\)").containsMatchIn(src))
        assertTrue(Regex("override fun onPause\\(\\)[^\\n]*AppForeground\\.paused\\(\\)").containsMatchIn(src))
    }
}
