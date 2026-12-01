package me.proctor.shieldplayer.sync

import me.proctor.shieldplayer.sync.SyncManager.StreamsProblem
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Living room 1.17 #7: Settings said "Synced 0 s ago with raspberrypi" and right below it "Streams on this TV: Hub
 * not reachable." Every reason the streams view is missing now has its own line, and none of them says the hub is
 * unreachable while the sync line says it just synced.
 */
class StreamsTextTest {
    @Test fun neverUnreachableWhileSynced() {
        for (p in StreamsProblem.entries) {
            val text = SyncManager.StreamsText.of(p, syncOk = true)
            assertFalse("$p: $text", text.contains("not reachable", ignoreCase = true))
        }
    }

    @Test fun anOlderHubSaysSo() {
        assertTrue(SyncManager.StreamsText.of(StreamsProblem.NO_PRIORITY, true).startsWith("This hub doesn't do stream priority yet"))
        assertTrue(SyncManager.StreamsText.of(StreamsProblem.UNREACHABLE, syncOk = false).startsWith(HubWords.DOWN)) // 1.22 wording
    }
}
