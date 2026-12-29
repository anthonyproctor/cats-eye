package me.proctor.shieldplayer

import android.os.Looper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import me.proctor.shieldplayer.guide.GuideBuilder
import me.proctor.shieldplayer.guide.GuideCache
import me.proctor.shieldplayer.guide.GuideRepository
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.concurrent.atomic.AtomicInteger

/** 1.49.2: an app left running for days keeps its guide (a family's TV, 12/28/2026: "No guide information" on every channel). Made-up channels; time is the test's own. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class GuideKeepsUpTest {
    private val hour = 3600_000L
    @Volatile private var now = 1_798_480_800_000L
    private val asked = AtomicInteger(); private val together = AtomicInteger(); @Volatile private var most = 0
    @Volatile private var down = false
    @Volatile private var hold = false
    /** How many hours of listings the provider sends. */
    @Volatile private var sends = 72
    /** Its listings end at the next midnight, however many hours that is. */
    @Volatile private var tillMidnight = false
    private var front = true; private var plays = GuideCache.Playing.NOTHING
    private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    private lateinit var g: GuideRepository
    private val ch = Channel("1", "Channel One", "c", 1, null, "one.tv")

    private fun xml(): String {
        val f = DateTimeFormatter.ofPattern("yyyyMMddHHmmss Z").withZone(ZoneOffset.UTC); val t = now / 1000 / 3600 * 3600
        val hours = if (tillMidnight) 24 - (t / 3600 % 24).toInt() else sends
        return (0 until hours).joinToString("", "<tv>", "</tv>") { """<programme start="${f.format(Instant.ofEpochSecond(t + it * 3600L))}" stop="${f.format(Instant.ofEpochSecond(t + (it + 1) * 3600L))}" channel="one.tv"><title>Show ${t / 3600 + it}</title></programme>""" }
    }
    /** Waits for what's running, without moving the app's clock. */
    private fun until(what: String, ok: () -> Boolean) { val end = System.currentTimeMillis() + 20_000; while (!ok()) { assertTrue("in vain: $what", System.currentTimeMillis() < end); shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(5) } }
    private fun quiet() { repeat(20) { shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(5) }; until("the refresh ends") { !g.updating } }
    /** Time goes by, a minute at a time. */
    private fun pass(ms: Long) { repeat((ms / 60_000).toInt()) { now += 60_000; shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMinutes(1)); if (g.updating) quiet() }; quiet() }
    private fun on() = g.nowNext(ch, now / 1000)?.now?.title

    @Before fun up() {
        g = GuideRepository(RuntimeEnvironment.getApplication(), scope)
        g.clock = { now }; g.foreground = { front }; g.playing = { plays }
        g.open = {
            asked.incrementAndGet(); most = maxOf(most, together.incrementAndGet())
            try { while (hold) Thread.sleep(5); if (down) throw java.io.IOException("unreachable"); xml().reader() } finally { together.decrementAndGet() }
        }
        g.start(Credentials("http://tv.example", "made-up", "made-up"), "acct", listOf(CategoryGroup(Category("c", "News"), listOf(ch))))
        until("the first guide") { g.data != null && !g.updating }; quiet()
        assertEquals(1, asked.get()); assertNotNull(on())
    }
    @After fun down() { hold = false; g.stop(); scope.cancel() }

    @Test fun leftRunningItRefreshesByItself() {
        pass(11 * hour); assertEquals("fresh enough", 1, asked.get())
        pass(2 * hour); assertEquals("past 12 hours", 2, asked.get())
        pass(5 * 24 * hour); assertNotNull("days later there's still a guide", on())
        assertTrue("about twice a day, not more: ${asked.get()}", asked.get() in 10..13)
    }

    @Test fun comingBackToTheFrontRefreshes() {
        front = false; pass(30 * hour); assertEquals("nothing in the background", 1, asked.get())
        front = true; g.check(); quiet(); assertEquals(2, asked.get())
        g.check(); quiet(); assertEquals("and not again", 2, asked.get())
    }

    @Test fun oneAtATime() {
        front = false; pass(13 * hour); front = true; hold = true
        g.check(); until("it asks") { asked.get() == 2 }
        g.check(); g.update(); g.check(); repeat(20) { shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(5) }
        assertEquals("Updating guide…", g.status); hold = false; quiet()
        assertEquals(2, asked.get()); assertEquals("one at a time", 1, most)
    }

    @Test fun aFailureKeepsTheGuideAndBacksOff() {
        down = true; front = false; pass(13 * hour); front = true; val was = g.data
        g.check(); quiet(); assertEquals(2, asked.get()); assertTrue("the old guide", was === g.data); assertNotNull(on())
        assertTrue(g.status, g.status.startsWith("Couldn't update the guide.") && g.status.endsWith("updated 13 h ago"))
        repeat(5) { g.check(); quiet() }; assertEquals("coming back doesn't skip the wait", 2, asked.get())
        g.update(); quiet(); assertEquals("the button does", 3, asked.get())
        now += 90_000; g.check(); quiet(); assertEquals("a second failure waits longer", 3, asked.get())
        now += 60_000; g.check(); quiet(); assertEquals(4, asked.get())
        down = false; now += 5 * 60_000; g.check(); quiet(); assertEquals("just now", g.status.substringAfter("updated ")); assertTrue(was !== g.data)
    }

    @Test fun anEmptyGuideNeverReplacesOneThatStillShows() {
        pass(11 * hour); sends = 0; pass(3 * hour); assertTrue(asked.get() > 1); assertNotNull("still there", on()); assertTrue(g.status, g.status.startsWith("Couldn't"))
        sends = 72; pass(hour); assertTrue(g.status, g.status.startsWith("Guide data"))
    }

    /** The provider answers, with nothing, once the guide has run out: that's no guide to keep for 12 hours. */
    @Test fun anEmptyAnswerAfterItRanOutIsAskedAgain() {
        front = false; pass(80 * hour); assertEquals(null, on()); sends = 0; front = true; g.check(); quiet(); assertEquals("Your provider sent no guide data", g.status)
        sends = 72; pass(3 * hour); assertNotNull("three hours later, not twelve", on())
    }
    /** Under two hours left, and an empty answer: what's left still shows. */
    @Test fun anEmptyAnswerNeverTakesTheLastHour() { front = false; pass(71 * hour + 1); assertNotNull(on()); sends = 0; front = true; g.check(); quiet(); assertNotNull("still something on", on()) }

    /** Cut off, too big or too slow every time, with nothing left to show. */
    @Test fun aDownloadThatAlwaysFailsStaysAwayFromAMovie() {
        front = false; pass(80 * hour); down = true; front = true; asked.set(0); plays = GuideCache.Playing.TITLE
        g.check(); quiet(); pass(5 * hour); assertEquals("never during a movie", 0, asked.get())
        plays = GuideCache.Playing.NOTHING; g.check(); quiet(); assertEquals("as it closes", 1, asked.get()); plays = GuideCache.Playing.TITLE; pass(3 * hour); assertEquals("nor its retries", 1, asked.get())
        plays = GuideCache.Playing.NOTHING; asked.set(0); pass(12 * hour); assertTrue("about hourly after the first few: ${asked.get()}", asked.get() in 12..18)
        val n = asked.get(); g.update(); quiet(); assertEquals("Update guide always works", n + 1, asked.get())
    }
    /** Beside a live channel: once as it runs out, and never every two hours from a provider that sends little. */
    @Test fun aShortGuideStaysAwayFromAChannel() { sends = 2; g.update(); quiet(); asked.set(0); plays = GuideCache.Playing.LIVE; pass(5 * hour); assertEquals(0, asked.get()); pass(19 * hour); assertTrue("every six hours at most: ${asked.get()}", asked.get() in 1..4) }

    /** 1.50: listings that end at midnight, and a channel left on from 9 PM to 9 AM. */
    @Test fun aGuideThatEndsAtMidnightIsThereInTheMorning() {
        tillMidnight = true; g.update(); quiet()
        while (now / hour % 24 != 21L) pass(hour)
        plays = GuideCache.Playing.LIVE; pass(12 * hour)
        assertEquals("9 AM", 9L, now / hour % 24); assertNotNull("a guide in the morning", on())
    }

    @Test fun theWaitAfterFailures() {
        val r = me.proctor.shieldplayer.guide.GuideRetry(); val m = 60_000L
        for (w in listOf(1L, 2, 4, 8, 10, 60, 60)) { r.failed(now); assertEquals(w * m, r.waitMs(now)) }
        assertTrue("a clock set back a day doesn't stop it", r.ready(now - 24 * hour)); r.ok(); r.failed(now); assertEquals(m, r.waitMs(now))
    }

    /** It ran out with the provider unreachable: asked again as each wait ends (1, 2, 4, 8 and 10 minutes, then hourly), not at the next slow look. */
    @Test fun withNothingLeftItTriesSooner() {
        front = false; pass(80 * hour); assertEquals(null, on()); down = true; front = true; asked.set(0)
        g.check(); quiet(); pass(hour); assertTrue("in an hour: ${asked.get()}", asked.get() in 5..7)
        down = false; pass(61 * 60_000L); assertNotNull("back", on()); asked.set(0); pass(hour); assertEquals("and then it's quiet", 0, asked.get())
    }

    @Test fun playbackComesFirst() {
        plays = GuideCache.Playing.LIVE; pass(20 * hour); assertEquals("not while something plays", 1, asked.get())
        plays = GuideCache.Playing.NOTHING; g.check(); quiet(); assertEquals("as the player closes", 2, asked.get())
        plays = GuideCache.Playing.LIVE; pass(69 * hour); assertEquals("three hours left", 2, asked.get())
        pass(3 * hour); assertEquals("about to run out: it can't wait", 3, asked.get()); assertNotNull(on())
    }

    /** A provider that sends a day, or a few hours: what counts is where its listings end, not the three days we'd keep. */
    @Test fun aShortGuideIsKnownToRunOut() {
        sends = 24; g.update(); quiet(); asked.set(0); plays = GuideCache.Playing.LIVE
        pass(20 * hour); assertEquals(0, asked.get()); pass(3 * hour); assertEquals(1, asked.get()); assertNotNull(on())
        plays = GuideCache.Playing.NOTHING; sends = 4; g.update(); quiet(); asked.set(0); pass(24 * hour); assertTrue("never more than every two hours: ${asked.get()}", asked.get() in 8..12)
    }

    @Test fun theAgeIsWorkedOutWhenShown() {
        assertTrue(g.status, g.status.endsWith("updated just now"))
        front = false; pass(5 * hour); assertTrue(g.status, g.status.endsWith("updated 5 h ago")); pass(17 * hour); assertTrue(g.status, g.status.endsWith("updated 22 h ago"))
    }

    /** Signing in again while a refresh runs: it never looks busy for good. */
    @Test fun aStartDuringARefreshLeavesNothingStuck() {
        hold = true; g.update(); until("it asks") { asked.get() == 2 }
        g.start(Credentials("http://tv.example", "made-up", "made-up"), "acct", listOf(CategoryGroup(Category("c", "News"), listOf(ch)))); hold = false
        until("the saved guide") { g.data != null }; quiet(); val n = asked.get(); pass(13 * hour); assertTrue("still refreshes: ${asked.get()}", asked.get() > n)
    }

    @Test fun whereListingsEnd() {
        fun b(vararg hours: Int) = GuideBuilder(null, 0, 1_000_000, null).also { b -> hours.forEachIndexed { i, h -> b.programme("c$i", 3600, 3600 + h * 3600L, "x", null) } }.build(0, null)
        assertEquals("half the channels", 3600 + 5 * 3600L, b(1, 5, 90).runsOut); assertEquals(0L, b().runsOut)
        val h = GuideCache.MIN_GAP_MS
        assertTrue(GuideCache.isDue(b(1, 5, 90), h, GuideCache.Playing.NOTHING)); assertFalse(GuideCache.isDue(b(20, 20), h, GuideCache.Playing.NOTHING)); assertFalse("only just asked", GuideCache.isDue(b(1, 5, 90), h - 1, GuideCache.Playing.NOTHING))
        assertFalse(GuideCache.isDue(b(1, 5, 90), h, GuideCache.Playing.LIVE)); assertTrue(GuideCache.isDue(b(1, 2, 90), h, GuideCache.Playing.LIVE)); assertFalse("it came with no more than that", GuideCache.isDue(b(1, 1, 90), h, GuideCache.Playing.LIVE)); assertTrue("six hours on", GuideCache.isDue(b(1, 1, 90), 3 * h, GuideCache.Playing.LIVE)); assertFalse(GuideCache.isDue(b(1, 1, 90), 3 * h - 1, GuideCache.Playing.LIVE)); assertFalse(GuideCache.isDue(b(1, 2, 90), h, GuideCache.Playing.TITLE))
        assertTrue("an empty one", GuideCache.isDue(b(), h, GuideCache.Playing.NOTHING))
    }

    @Test fun aGridLeftOpenGoesBackToNow() {
        val open = 1_798_480_800L; val base = open - 2 * 3600
        assertFalse("just opened", GuideNav.leftBehind(base, open, Long.MAX_VALUE)); assertFalse(GuideNav.leftBehind(base, open + 3600, Long.MAX_VALUE))
        assertTrue("hours later", GuideNav.leftBehind(base, open + 22 * 3600, 22 * hour)); assertFalse("someone's looking at it", GuideNav.leftBehind(base, open + 22 * 3600, 60_000))
    }
}
