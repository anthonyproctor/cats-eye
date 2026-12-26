package me.proctor.shieldplayer.shots

import android.os.Looper
import android.view.KeyEvent
import me.proctor.shieldplayer.LookId
import me.proctor.shieldplayer.Tab
import me.proctor.shieldplayer.ViewOptions
import me.proctor.shieldplayer.ui.UiProbe
import org.junit.Assert.assertTrue
import org.junit.Test
import org.robolectric.Shadows.shadowOf

/**
 * 1.47: leaving the page for the tabs (Back, or Up; Left in Library rail) holds when its rows change at that very moment, before
 * the press or after it, by any number of frames: focus put back for a card that went away never takes it from the tabs.
 */
abstract class GridLeave(protected val look: LookId) : GridRows() {
    protected val canvas = android.graphics.Canvas(android.graphics.Bitmap.createBitmap(1920, 1080, android.graphics.Bitmap.Config.ARGB_8888))
    protected fun frames(n: Int) = repeat(n) { shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(16)); harness.activity.window.decorView.draw(canvas) }
    /** A press with no time after it. */
    protected fun tap(code: Int, plain: Boolean = false) { if (!plain) harness.leaveTouchMode(); for (a in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) harness.activity.dispatchKeyEvent(KeyEvent(a, code)) }
    protected fun inPage() = !onTabs() && UiProbe.values["grid-has"] == "true"
    protected fun enter() {
        var n = 0
        while (!inPage() && n++ < 6) harness.key(if (look == LookId.RAIL) KeyEvent.KEYCODE_DPAD_RIGHT else down)
        assertTrue("$look: in the page (${UiProbe.values["hero-away"]}, grid ${UiProbe.values["grid-has"]}, ${UiProbe.focused.filterValues { it }.keys})", inPage())
    }
    protected fun stays(what: String) {
        harness.until(3_000) { onTabs() }; frames(40)
        assertTrue("$look $what: focus is on the tabs and stays there", onTabs() && UiProbe.values["grid-has"] != "true")
    }
}

abstract class GridLeaveBack(look: LookId) : GridLeave(look) {
    @Test fun back() {
        val h = harness; h.state.chooseLook(look); h.run(500)
        val points = h.state.resume; assertTrue(points.isNotEmpty())
        h.state.go(Tab.MOVIES)
        for (mode in listOf("grid", "list")) {
            h.state.setViewOptions("browse:MOVIES", ViewOptions(mode = mode)); h.run(800)
            for (gap in 0..4) {
                // Continue Watching goes (its focused card with it) or comes back above the page.
                resume(points); enter(); h.run(200)
                resume(emptyList()); frames(gap); tap(KeyEvent.KEYCODE_BACK); stays("$mode: the row went $gap frames before Back")
                enter(); resume(points); frames(gap); tap(KeyEvent.KEYCODE_BACK); stays("$mode: a row came $gap frames before Back")
                enter(); tap(KeyEvent.KEYCODE_BACK); frames(gap); resume(emptyList()); stays("$mode: the row went $gap frames after Back")
            }
            resume(points)
        }
    }
}

abstract class GridLeaveTwice(look: LookId) : GridLeave(look) {
    /** Back twice, quickly: the first closes the View panel, the second goes to the tabs, not back to the card. */
    @Test fun backTwice() {
        val h = harness; h.state.chooseLook(look); h.run(500); h.state.go(Tab.MOVIES)
        for (mode in listOf("grid", "list")) {
            h.state.setViewOptions("browse:MOVIES", ViewOptions(mode = mode)); h.run(800)
            // One task of the main thread at a time (a frame is one or two), so a press lands between any two steps of putting
            // focus back. By the clock it can't: the tests' stands still, and one tick runs them all.
            var between = 0
            for (steps in 1..40) {
                enter(); repeat(steps % 3) { h.key(down) }; h.state.viewOptionsAsk = true; h.run(200)
                assertTrue("the panel has focus", UiProbe.values["grid-has"] != "true")
                tap(KeyEvent.KEYCODE_BACK); repeat(steps) { shadowOf(Looper.getMainLooper()).runOneTask() }
                val back = UiProbe.values["grid-has"] == "true"
                // Plain: with focus nowhere for a moment, the harness's own help would put it on the tabs, which no TV does.
                UiProbe.values.remove("back"); tap(KeyEvent.KEYCODE_BACK, plain = true)
                if (UiProbe.values["back"] == null) { h.run(500); assertTrue("focus is back in the page", inPage()); continue } // the panel wasn't gone yet: it took this one too
                if (!back) between++
                stays("$mode: Back $steps steps after closing the panel")
                if (back) break // focus was back by then: nothing left to land in
            }
            assertTrue("$mode: some presses landed before focus was back ($between)", between > 0)
        }
    }
}

abstract class GridLeaveMidUp(look: LookId) : GridLeave(look) {
    /** Up (Left in Library rail) while focus is on its way back to its card: on the tabs or in the page, never nowhere, and never taken back. */
    @Test fun upBeforeFocusIsBack() {
        val h = harness; h.state.chooseLook(look); h.run(500); h.state.go(Tab.MOVIES)
        val out = if (look == LookId.RAIL) KeyEvent.KEYCODE_DPAD_LEFT else KeyEvent.KEYCODE_DPAD_UP
        for (mode in listOf("grid", "list")) {
            h.state.setViewOptions("browse:MOVIES", ViewOptions(mode = mode)); h.run(800)
            for (steps in 1..14) {
                enter(); h.state.viewOptionsAsk = true; h.run(200)
                tap(KeyEvent.KEYCODE_BACK); repeat(steps) { shadowOf(Looper.getMainLooper()).runOneTask() }
                tap(out, plain = true)
                if (UiProbe.values["bar-has"] == "true") stays("$mode: Up $steps steps after closing the panel")
                else { h.run(500); assertTrue("$look $mode: $steps steps: focus is somewhere", inPage() || onTabs()) }
            }
        }
    }
}

abstract class GridLeaveUp(look: LookId) : GridLeave(look) {
    @Test fun up() {
        val h = harness; h.state.chooseLook(look); h.run(500)
        val points = h.state.resume
        h.state.go(Tab.MOVIES)
        val out = if (look == LookId.RAIL) KeyEvent.KEYCODE_DPAD_LEFT else KeyEvent.KEYCODE_DPAD_UP
        for (mode in listOf("grid", "list")) {
            h.state.setViewOptions("browse:MOVIES", ViewOptions(mode = mode)); h.run(800)
            for (gap in 0..4) {
                resume(points); h.run(300); enter()
                tap(out); frames(gap); resume(if (gap % 2 == 0) emptyList() else points.reversed())
                var n = 0; while (!onTabs() && n++ < 6) { frames(3); if (!onTabs()) tap(out) }
                stays("$mode: rows changed $gap frames after leaving")
            }
        }
    }
}

abstract class GridLeaveLive(look: LookId) : GridLeave(look) {
    /** Live itself, whose rows change by the minute. */
    @Test fun backOnLive() {
        val h = harness; h.state.chooseLook(look); h.run(500)
        val a = h.state.guideChannels().flatMap { it.second }.map { it.streamId }.distinct().take(6)
        for (mode in listOf("grid", "list")) {
            h.state.setViewOptions("browse:LIVE", ViewOptions(mode = mode, size = "L")); recents(a); h.state.go(Tab.LIVE); h.run(1_000)
            for (gap in 0..3) {
                enter(); h.key(down)
                recents(if (gap % 2 == 0) a.reversed() else a.take(3)); frames(gap); tap(KeyEvent.KEYCODE_BACK); recents(a); stays("Live $mode: rows changed $gap frames before Back")
            }
        }
    }
}

// A class each: a second activity in one JVM may not get the window's focus.
class GridLeaveBackCinematicTest : GridLeaveBack(LookId.CINEMATIC)
class GridLeaveTwiceCinematicTest : GridLeaveTwice(LookId.CINEMATIC)
class GridLeaveMidUpCinematicTest : GridLeaveMidUp(LookId.CINEMATIC)
class GridLeaveUpCinematicTest : GridLeaveUp(LookId.CINEMATIC)
class GridLeaveLiveCinematicTest : GridLeaveLive(LookId.CINEMATIC)
class GridLeaveBackPillsTest : GridLeaveBack(LookId.PILLS)
class GridLeaveTwicePillsTest : GridLeaveTwice(LookId.PILLS)
class GridLeaveMidUpPillsTest : GridLeaveMidUp(LookId.PILLS)
class GridLeaveUpPillsTest : GridLeaveUp(LookId.PILLS)
class GridLeaveLivePillsTest : GridLeaveLive(LookId.PILLS)
class GridLeaveBackRailTest : GridLeaveBack(LookId.RAIL)
class GridLeaveTwiceRailTest : GridLeaveTwice(LookId.RAIL)
class GridLeaveMidUpRailTest : GridLeaveMidUp(LookId.RAIL)
class GridLeaveUpRailTest : GridLeaveUp(LookId.RAIL)
class GridLeaveLiveRailTest : GridLeaveLive(LookId.RAIL)
