package me.proctor.shieldplayer.shots

import androidx.activity.compose.setContent
import me.proctor.shieldplayer.ErrorKind
import me.proctor.shieldplayer.Friendly
import me.proctor.shieldplayer.sync.AwayRules
import me.proctor.shieldplayer.sync.AwayWords
import me.proctor.shieldplayer.ui.PlaybackErrorCard
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 1.50: what the player's card says when a TV can't play without the hub. Shots go to previews/away. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w960dp-h540dp-land-xhdpi")
class AwayCardTest {
    @Test fun eachReasonFitsItsCard() {
        val h = ShotHarness()
        val all = AwayRules.Says.entries.mapNotNull { s -> AwayWords.no(s)?.let { s.name.lowercase() to it } } + ("not_paired" to AwayWords.NOT_PAIRED) + ("hub_trouble" to AwayWords.HUB_TROUBLE)
        for ((name, b) in all) {
            h.activity.setContent { PlaybackErrorCard(Friendly(ErrorKind.STREAM_LIMIT, b.message, b.body, b.retry), null, canZap = true) }; h.step(500)
            assertTrue("$name: ${h.texts()}", h.texts().containsAll(listOf(b.message, b.body, b.retry)))
            h.shot("card_$name", settleMs = 300, folder = "away")
        }
    }
}
