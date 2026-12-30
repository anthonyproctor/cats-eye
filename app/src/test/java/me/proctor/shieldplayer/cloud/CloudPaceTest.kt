package me.proctor.shieldplayer.cloud

import me.proctor.shieldplayer.cloud.CloudPace.Companion.NEVER
import me.proctor.shieldplayer.cloud.CloudPace.Do.CHECK
import me.proctor.shieldplayer.cloud.CloudPace.Do.SEND
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Build spec, section 7: when, and nothing else. */
class CloudPaceTest {
    private var t = 1_000_000L
    private val p = CloudPace({ t }, { 0.0 })
    private fun due() = p.next().what
    private fun wait() = p.next().let { if (it.what != null) 0 else it.waitMs }
    private fun checked(left: Boolean = false) { assertEquals(CHECK, due()); p.done(CHECK, left) }

    @Test fun nothingBeforeHomeIsDrawn() {
        p.changed(); p.person(); p.now(); t += HOUR / 4; assertEquals(NEVER, wait())
        val q = CloudPace({ t }, { 0.0 }); t += 7_000; q.homeDrawn(); assertEquals(5_000L, q.next().waitMs); q.homeDrawn(); q.person(); q.changed(); assertEquals("a pick doesn't hurry it", 5_000L, q.next().waitMs); t += 4_999; assertEquals(1L, q.next().waitMs); t++; assertEquals(CHECK, q.next().what)
    }

    @Test fun everyFifteenMinutesInUse_andWhenSomebodyComes() {
        p.homeDrawn(); t += 5_000; checked(); assertEquals(15 * MINUTE, wait()); t += MINUTE; p.person(); assertEquals("just looked", 14 * MINUTE, wait()); t += 2 * MINUTE; p.person(); checked()
        p.front(false); t += 3 * HOUR; assertEquals("in the background: nothing", NEVER, wait()); p.changed(); assertEquals(NEVER, wait()); p.front(true); checked()
        t += 15 * MINUTE; p.touched(); checked(); t += 15 * MINUTE; checked(); t += 15 * MINUTE; assertEquals("half an hour without a press: nothing", NEVER, wait()); p.changed(); assertEquals(NEVER, wait()); p.touched(); assertEquals(CHECK, due())
    }

    @Test fun aChangeGoesHalfAMinuteLater() {
        p.homeDrawn(); t += 5_000; checked(); p.changed(); assertEquals(30_000L, wait()); t += 20_000; p.changed(); assertEquals("after the last one", 30_000L, wait()); t += 30_000; assertEquals(SEND, due()); p.done(SEND, false); assertTrue(wait() > 10 * MINUTE)
        val from = t; p.changed(); while (due() == null) { t += 10_000; p.changed(); p.touched() }; assertEquals("somebody who never stops doesn't hold it up for ever", 10 * MINUTE, t - from)
    }

    @Test fun whilePlaying() {
        p.homeDrawn(); t += 5_000; checked(); p.player(true); t += 2 * HOUR; assertEquals("nothing changed: nothing, and no reading", NEVER, wait())
        val from = t; var n = 0; repeat(60) { t += MINUTE; p.changed(); if (due() != null) { assertEquals(SEND, due()); p.done(SEND, false); n++ } }; assertEquals("a place saved every minute for an hour (${(t - from) / MINUTE} min)", 6, n)
        t += MINUTE; p.done(SEND, false); p.changed(); p.paused(true); p.changed(); assertEquals(30_000L, wait()); p.paused(false); assertTrue("playing on", wait() > 30_000); p.paused(true); t += 30_000; assertEquals(SEND, due()); p.done(SEND, false)
        p.changed(); p.player(false); assertEquals("stopped: the check that was due", CHECK, due())
    }

    @Test fun waitsLongerAndLonger() {
        p.homeDrawn(); t += 5_000; val waits = (1..7).map { p.touched(); assertEquals(CHECK, due()); assertEquals(it, p.failed()); wait().also { w -> t += w } }
        assertEquals(listOf(1, 2, 4, 8, 10, 10, 10).map { it * MINUTE }, waits); p.failed(HOUR); p.touched(); t += 59 * MINUTE; p.touched(); assertEquals("what Google asked for", MINUTE, wait()); p.now(); assertEquals("but not when somebody presses Sync now", CHECK, due()); p.done(CHECK, false); assertEquals(1, p.failed())
        val q = CloudPace({ t }, { 1.0 }); q.homeDrawn(); t += 5_000; q.failed(); assertEquals("and never all TVs at once", 72_000L, q.next().waitMs)
    }

    @Test fun fullStorage() {
        p.homeDrawn(); t += 5_000; p.changed(); assertTrue(p.mayWrite()); assertEquals(CHECK, due()); p.noWrites(); assertFalse(p.mayWrite())
        var checks = 0; for (i in 1..59) { t += MINUTE; p.touched(); while (due() != null) { assertEquals("only reading", CHECK, due()); assertFalse(p.mayWrite()); p.done(CHECK, true, saved = false); checks++ } }; assertEquals(3, checks)
        t += MINUTE; p.touched(); assertTrue(p.mayWrite()); assertTrue(due() != null); p.noWrites(); p.now(); assertTrue("Sync now tries", p.mayWrite()); p.done(CHECK, false); assertTrue(p.mayWrite())
    }

    @Test fun moreForTheHubComesSoon() { p.homeDrawn(); t += 5_000; checked(); p.more(); assertEquals(30_000L, wait()); t += 30_000; checked(); p.cutShort(); p.now(); checked(); t += 15 * MINUTE; p.cutShort(); assertEquals("a join came in between", 30_000L, wait()) }
}
