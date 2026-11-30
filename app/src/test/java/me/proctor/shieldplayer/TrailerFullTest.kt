package me.proctor.shieldplayer

import android.content.Intent
import androidx.compose.ui.input.key.Key
import me.proctor.shieldplayer.ui.TrailerFull
import me.proctor.shieldplayer.ui.TrailerFull.Action
import me.proctor.shieldplayer.ui.TrailerFull.Phase
import me.proctor.shieldplayer.ui.TrailerHost
import me.proctor.shieldplayer.ui.YoutubeIntent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Owner bug (1.17): trailers play in the app, full screen with sound; an embed that refuses falls back to YouTube. */
@RunWith(RobolectricTestRunner::class)
class TrailerFullTest {
    @Test fun embedErrorsFallBackToOpenInYoutube() {
        assertTrue(TrailerFull.embedRefused(101)); assertTrue(TrailerFull.embedRefused(150))
        assertFalse(TrailerFull.embedRefused(5))
        assertEquals("This trailer can't play here", TrailerFull.CANT_PLAY)
        assertEquals("Open in YouTube", TrailerFull.OPEN_IN_YOUTUBE)
        // The page reports the embed's own code, so 101 and 150 can be told apart from a network failure.
        val page = TrailerHost.html("dQw4w9WgXcQ", 7, full = true)
        assertTrue(page.contains("CatsEye.failedCode(7,(e&&e.data)|0)"))
        assertTrue("full screen plays with sound", page.contains("mute:0") && page.contains("unMute()"))
        assertTrue("previews stay muted", TrailerHost.html("dQw4w9WgXcQ", 7).contains("mute:1"))
    }

    @Test fun openInYoutubeIsTheWatchLinkPinnedToTheTvApp() {
        val i = YoutubeIntent.build("dQw4w9WgXcQ", YoutubeIntent.TV_PACKAGE)
        assertEquals(Intent.ACTION_VIEW, i.action)
        assertEquals("https://www.youtube.com/watch?v=dQw4w9WgXcQ", i.dataString) // not vnd.youtube:, which opened its home
        assertEquals("com.google.android.youtube.tv", i.`package`)
        assertTrue(i.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)
        assertFalse("no standalone-player extras (they stall YouTube on the Shield)", i.hasExtra("force_fullscreen"))
    }

    @Test fun trailerOpensTheYoutubeTvPlayerActivity() {
        // Living room 1.17 #5: the watch link sent to the TV app's ShellActivity starts the video on the Shield.
        val i = YoutubeIntent.build("dQw4w9WgXcQ", YoutubeIntent.TV_PACKAGE, YoutubeIntent.TV_ACTIVITY)
        assertEquals("https://www.youtube.com/watch?v=dQw4w9WgXcQ", i.dataString)
        assertEquals("com.google.android.youtube.tv", i.component?.packageName)
        assertEquals("com.google.android.apps.youtube.tv.activity.ShellActivity", i.component?.className)
        assertTrue(i.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)
    }

    @Test fun keysOnTheFullScreenTrailer() {
        assertEquals(Action.TOGGLE, TrailerFull.action(Key.DirectionCenter, Phase.PLAYING))
        assertEquals(Action.TOGGLE, TrailerFull.action(Key.MediaPlayPause, Phase.PAUSED))
        assertEquals(Action.BACK_10, TrailerFull.action(Key.DirectionLeft, Phase.PLAYING))
        assertEquals(Action.AHEAD_10, TrailerFull.action(Key.DirectionRight, Phase.PAUSED))
        assertEquals(Action.CLOSE, TrailerFull.action(Key.Back, Phase.LOADING))
        // Failed: the panel's buttons own the D-pad; Back still closes.
        assertEquals(Action.NONE, TrailerFull.action(Key.DirectionCenter, Phase.FAILED))
        assertEquals(Action.CLOSE, TrailerFull.action(Key.Back, Phase.FAILED))
        // Never on Fire TV or in Light mode (the external app stays there).
        assertTrue(TrailerFull.inApp(fireTv = false, light = false))
        assertFalse(TrailerFull.inApp(fireTv = true, light = false)); assertFalse(TrailerFull.inApp(fireTv = false, light = true))
    }
}
