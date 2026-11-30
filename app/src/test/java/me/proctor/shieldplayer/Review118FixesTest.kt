package me.proctor.shieldplayer

import me.proctor.shieldplayer.guide.GuideBuilder
import me.proctor.shieldplayer.guide.GuideRepository
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Fixes from docs/reviews/review-1.18.md (MED 1 to 3, LOW 4, 6, 7). */
class Review118FixesTest {
    // ---------------------------------------------------------------- MED 1: a +12 h shift still finds "now"

    private fun guide(keepPastS: Long, nowSec: Long) = GuideBuilder(setOf("ch"), nowSec - keepPastS, nowSec + 3 * 86_400, null).apply {
        // As sent, the programme on now (real time) is stamped 12 h earlier.
        programme("ch", nowSec - 12 * 3600 - 1800, nowSec - 12 * 3600 + 1800, "The News", null)
        programme("ch", nowSec - 12 * 3600 + 1800, nowSec - 12 * 3600 + 5400, "The Late Show", null)
    }.build(nowSec * 1000, null)

    @Test fun aTwelveHourShiftFindsWhatsOnNow() {
        val now = 1_800_000_000L
        val old = guide(6 * 3600L, now) // what 1.18 kept before the review: the programme was dropped at refresh
        assertNull(old.list("ch"))
        val kept = guide(GuideRepository.keepPastS(12), now)
        val l = kept.list("ch")!!
        val asSentNow = now - 12 * 3600
        assertEquals("The News", kept.title(l, l.firstEndingAfter(asSentNow)))
        assertEquals(18 * 3600L, GuideRepository.keepPastS(12))
        // Review 1.18-b MED A: with no shift (the common case) the guide keeps 6 h back, as in 1.17, so a large lineup
        // doesn't lose channels to the programme cap; an earlier shift needs no history either.
        assertEquals(6 * 3600L, GuideRepository.keepPastS(0))
        assertEquals(6 * 3600L, GuideRepository.keepPastS(-5))
        assertEquals(7 * 3600L, GuideRepository.keepPastS(1))
    }

    @Test fun aSavedGuideThatDoesntReachTheShiftIsFetchedAgain() {
        val now = 1_800_000_000L
        assertTrue(GuideRepository.covers(now - 6 * 3600, now + 3 * 86_400, now, 0))
        assertFalse("a 1.17 guide (6 h back) can't serve +12 h", GuideRepository.covers(now - 6 * 3600, now + 3 * 86_400, now, 12))
        assertTrue(GuideRepository.covers(now - 18 * 3600, now + 3 * 86_400, now, 12))
        assertTrue(GuideRepository.covers(now - 18 * 3600, now + 3 * 86_400, now, -12))
        assertFalse("not enough ahead for -12 h", GuideRepository.covers(now - 18 * 3600, now + 12 * 3600, now, -12))
    }

    // ---------------------------------------------------------------- MED 2: one pause counts once

    @Test fun aLongPauseAndItsReconnectCountOnce() {
        val p = PauseCycle(); val c = StallCounter(); c.tuned(0)
        var counted = 0
        // Plays, runs dry, freezes for 10 s, the app reconnects (its own buffering), plays again.
        p.ready()
        if (p.buffering()) { counted++; c.stall(20_000) }
        if (p.freeze()) { counted++; c.stall(30_000) }
        p.restart()
        if (p.buffering()) { counted++; c.stall(31_000) }
        p.ready()
        assertEquals(1, counted)
        // A network error while playing, then the HLS fallback: the fallback's buffering isn't a pause.
        p.restart()
        assertFalse(p.buffering())
        p.ready()
        // A freeze the player never reports as buffering counts once, and the reconnect after it doesn't.
        assertTrue(p.freeze())
        p.restart()
        assertFalse(p.buffering())
        p.ready()
        // Two separate ordinary pauses are two.
        assertTrue(p.buffering()); p.ready()
        assertTrue(p.buffering()); p.ready()
    }

    @Test fun twoLongPausesDontReachTheThreshold() {
        // The review's scenario: two long pauses in two minutes, each with the app's reconnect. Before: 4 counts, fired.
        val p = PauseCycle(); val c = StallCounter(); c.tuned(0)
        var fired = false
        for (start in listOf(20_000L, 70_000L)) {
            p.ready()
            if (p.buffering()) fired = fired or c.stall(start)
            if (p.freeze()) fired = fired or c.stall(start + 10_000)
            p.restart()
            if (p.buffering()) fired = fired or c.stall(start + 11_000)
        }
        p.ready()
        assertFalse(fired)
        assertEquals(2, c.recent)
    }

    // ---------------------------------------------------------------- MED 3: a buffer set by hand wins

    @Test fun aBufferSetByHandIsNeverOfferedAgain() {
        val cable = NetLink(NetLink.Kind.ETHERNET)
        val a = Doctor.advise(cable, 6_000_000, 6_000_000, BufferPreset.FAST, null, autoRaised = false, bufferSetByHand = true)
        assertNotEquals(DoctorFix.BIGGER_BUFFER, a.fix)
        assertEquals(DoctorFix.RECONNECT, a.fix)
        val b = Doctor.advise(cable, 6_000_000, 6_000_000, BufferPreset.NORMAL, "2" to "ESPN HD", autoRaised = true, bufferSetByHand = true)
        assertEquals(DoctorFix.LIGHTER_FEED, b.fix)
        // Without a hand-set buffer the fix is still offered.
        assertEquals(DoctorFix.BIGGER_BUFFER, Doctor.advise(cable, 6_000_000, 6_000_000, BufferPreset.FAST, null).fix)
    }

    @Test fun pickingABufferByHandForgetsTheDoctorsEntry() {
        val m = BufferMemory()
        m.raise("7", 0)
        assertTrue(m.raised("7", 1))
        assertTrue(m.forget("7"))
        assertFalse(m.raised("7", 1))
        assertEquals(0, m.raisedCount(1))
        assertFalse(m.forget("7"))
        assertEquals("Normal picked by hand now really plays Normal", BufferPreset.NORMAL, effectiveBuffer(BufferPreset.NORMAL, m.raised("7", 1)))
    }

    // ---------------------------------------------------------------- LOW 4, 6, 7

    @Test fun remindersMoveWithTheShift() {
        val l = ReminderList(listOf(Reminder("9", "News", "The News", 1_000, 4_600)))
        val moved = l.shifted(3_600)
        assertEquals(4_600L, moved.items.single().start)
        assertEquals(8_200L, moved.items.single().stop)
        assertTrue(moved.has("9", 4_600))
        assertTrue(l.shifted(0) === l)
    }

    @Test fun channelNumberAndMediaKeysPassTheCard() {
        for (k in listOf(android.view.KeyEvent.KEYCODE_CHANNEL_UP, android.view.KeyEvent.KEYCODE_CHANNEL_DOWN, android.view.KeyEvent.KEYCODE_0,
                android.view.KeyEvent.KEYCODE_9, android.view.KeyEvent.KEYCODE_NUMPAD_5, android.view.KeyEvent.KEYCODE_MEDIA_FAST_FORWARD))
            assertTrue("$k", PlaybackDoctorKeys.passesCard(k))
        for (k in listOf(android.view.KeyEvent.KEYCODE_DPAD_UP, android.view.KeyEvent.KEYCODE_DPAD_DOWN, android.view.KeyEvent.KEYCODE_DPAD_CENTER,
                android.view.KeyEvent.KEYCODE_BACK, android.view.KeyEvent.KEYCODE_ENTER))
            assertFalse("$k", PlaybackDoctorKeys.passesCard(k))
    }

    @Test fun leavingSettingsDropsTheJumpsReturn() {
        SettingsMenu.backTo = Screen.Settings
        SettingsMenu.focusBlock = SettingsMenu.Block.GUIDE
        SettingsMenu.leftSettings()
        assertNull(SettingsMenu.backTo)
        assertNull(SettingsMenu.focusBlock)
    }

    // ---------------------------------------------------------------- review 1.18-b

    @Test fun clearCacheNeverStartsASecondRefresh() {
        val g = me.proctor.shieldplayer.guide.RefreshGate()
        assertTrue("nothing running: start now", g.ask(running = false))
        assertFalse("one running: don't start beside it", g.ask(running = true))
        assertFalse("asked twice: still one more, not two", g.ask(running = true))
        assertTrue("when it ends, run once more", g.finished())
        assertFalse("and only once", g.finished())
    }

    @Test fun aToggleSavesAgainstTheRecordAsItIsNow() {
        // Another TV added the Chiefs after this page opened; unchecking the Bucks here must not drop them.
        val store = me.proctor.shieldplayer.sync.RecordStore("dev")
        me.proctor.shieldplayer.sync.Teams.save(store, listOf("nfl.den", "nba.mil"))
        val pageOpenedWith = me.proctor.shieldplayer.sync.Teams.selected(store)
        me.proctor.shieldplayer.sync.Teams.save(store, pageOpenedWith + "nfl.kc") // synced in from the phone
        val now = me.proctor.shieldplayer.ui.YourTeams.toggle(me.proctor.shieldplayer.sync.Teams.selected(store), "nba.mil")
        me.proctor.shieldplayer.sync.Teams.save(store, now)
        assertEquals(listOf("nfl.den", "nfl.kc"), me.proctor.shieldplayer.sync.Teams.selected(store))
        // The UI does exactly this (reads Teams.selected at click time).
        val src = java.io.File(listOf("src/main", "app/src/main").first { java.io.File(it).isDirectory }, "java/me/proctor/shieldplayer/ui/PlaybackDoctorUi.kt").readText()
        assertTrue(src.contains("YourTeams.toggle(me.proctor.shieldplayer.sync.Teams.selected(state.sync.store), key)"))
    }

    @Test fun unreadableEntriesAreShownAndCanBeDropped() {
        val store = me.proctor.shieldplayer.sync.RecordStore("dev")
        store.put("cfg/teams", me.proctor.shieldplayer.sync.Json.obj("teams" to listOf("nfl.den", "Giants")))
        assertEquals(listOf("Giants"), me.proctor.shieldplayer.sync.Teams.unreadable(store))
        assertEquals(1, me.proctor.shieldplayer.sync.Teams.dropUnreadable(store))
        assertEquals(listOf("nfl.den"), me.proctor.shieldplayer.sync.Teams.stored(store))
        assertEquals(0, me.proctor.shieldplayer.sync.Teams.dropUnreadable(store))
    }

    @Test fun theSetupPageNeverEmptiesTeamsWithoutAClear() {
        val src = java.io.File(listOf("src/main", "app/src/main").first { java.io.File(it).isDirectory }, "java/me/proctor/shieldplayer/sync/SetupServer.kt").readText()
        assertTrue(src.contains("isNullOrEmpty() && m[\"clear\"] != true) return fail("))
        val html = java.io.File(listOf("src/main", "app/src/main").first { java.io.File(it).isDirectory }, "assets/setup.html").readText()
        assertTrue("the page sends clear only when it removes the last team", html.contains("clear:t.length===0"))
        assertTrue("and shows entries that name no team", html.contains("can't tell which team"))
    }
}
