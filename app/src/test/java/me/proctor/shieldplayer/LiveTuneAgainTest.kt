package me.proctor.shieldplayer

import androidx.media3.common.Player
import org.junit.Assert.assertEquals
import org.junit.Test

/** 1.48: a reminder for the channel already on touches a player that's playing or loading not at all, and starts one that isn't. */
class LiveTuneAgainTest {
    /** A player in any state asked for, counting what would restart or move the picture. A JVM has no decoder to really play with. */
    private class Fake(var state: Int, var wanted: Boolean = true) {
        var prepares = 0; var others = ArrayList<String>()
        val player: Player = java.lang.reflect.Proxy.newProxyInstance(Player::class.java.classLoader, arrayOf(Player::class.java)) { _, m, _ ->
            when (m.name) {
                "getPlaybackState" -> state
                "getPlayWhenReady" -> wanted
                "prepare" -> { prepares++; state = Player.STATE_BUFFERING; wanted = true; null }
                else -> { others += m.name; null }
            }
        } as Player
        fun ask(broken: Boolean = false) { if (LiveTuneGuard.startAgain(player, broken)) player.prepare() }
    }

    @Test fun onlyAPlayerThatIsntPlayingIsStartedAgain() {
        for (s in listOf(Player.STATE_READY, Player.STATE_BUFFERING)) {
            val f = Fake(s); repeat(3) { f.ask() }
            assertEquals("playing or loading ($s): left alone", 0, f.prepares); assertEquals(emptyList<String>(), f.others)
        }
        for (f in listOf(Fake(Player.STATE_IDLE), Fake(Player.STATE_ENDED), Fake(Player.STATE_READY, wanted = false))) {
            f.ask(); assertEquals("stopped, ended or paused: once", 1, f.prepares); f.ask(); assertEquals("and then it's playing", 1, f.prepares)
        }
        Fake(Player.STATE_READY).let { it.ask(broken = true); assertEquals("an error is up", 1, it.prepares) }
    }
}
