package me.proctor.shieldplayer.shots

import android.view.KeyEvent
import me.proctor.shieldplayer.HeroMode
import me.proctor.shieldplayer.LookId
import me.proctor.shieldplayer.Tab
import me.proctor.shieldplayer.UiSize
import me.proctor.shieldplayer.ui.UiProbe
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Review 1.22 B-S5: "Slides away" still behaves as 1.21 (the hero leaves with focus in the rows and the rows take the
 * room), and with the hero pinned the last row is reachable, whole, with its title at the top of the rows.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w960dp-h540dp-land-xhdpi")
class HeroModesTest {
    private val px = 2f
    private val screenH = 1080f

    @Test fun slidesAwayAndPinnedLastRow() {
        val h = ShotHarness()
        h.dirOverride = java.io.File(java.io.File(System.getProperty("catseye.previews") ?: "build/previews/1.17").parentFile, "1.22")
        h.state.go(Tab.HOME); h.settle(600)
        h.state.chooseLook(LookId.CINEMATIC); h.state.chooseSize(UiSize.COMPACT); h.settle(800)

        // 1. Pinned: Down to the last row; its focused card is whole and its title sits at the top of the rows.
        UiProbe.boxes.clear()
        h.state.go(Tab.MOVIES); h.settle(1_200)
        h.shot("pinned_movies_open", settleMs = 1_000) // a capture draws frames (the harness focuses on a drawn frame)
        var waited = 0
        while (UiProbe.boxes["focusedcard"] == null && waited < 3_000) { h.settle(200); waited += 200 }
        var last: String? = null
        for (i in 0 until 60) {
            h.press(KeyEvent.KEYCODE_DPAD_DOWN); h.settle(250); if (i % 4 == 3) h.shot("pinned_movies_step", settleMs = 300)
            val now = UiProbe.values["home-focus-row"]
            if (now == last && i > 3) break
            last = now
        }
        h.settle(1_200)
        h.shot("pinned_movies_last_row", settleMs = 1_000)
        val card = UiProbe.boxes["focusedcard"]
        val rows = UiProbe.boxes["rows"]
        val title = last?.let { UiProbe.boxes["rowtitle:$it"] }
        assertTrue("pinned: a focused card on the last row ($last)", card != null)
        assertTrue("pinned: the last row's focused card is whole ($card)", card!!.bottom + 6f * px <= screenH + 1)
        if (rows != null && title != null) assertTrue("pinned: the last row's title is at the top of the rows (${title.top} vs ${rows.top})",
            title.top >= rows.top - 1 && title.top <= rows.top + 30f * px)
        assertTrue("pinned: the pinned hero is up (${UiProbe.values["hero-away"]})", UiProbe.values["hero-away"]?.startsWith("true") == true)
        // 2. Slides away (1.21): Movies opens with the hero up; one row down the hero goes and the rows move up.
        h.state.go(Tab.HOME); h.settle(600)
        h.state.chooseHeroMode(HeroMode.SLIDES)
        UiProbe.boxes.clear()
        h.state.go(Tab.MOVIES); h.settle(1_500)
        var w2 = 0
        while (UiProbe.boxes["focusedcard"] == null && w2 < 3_000) { h.settle(200); w2 += 200 }
        h.shot("slides_movies_open", settleMs = 1_000)
        val rowsOpen = UiProbe.boxes["rows"]?.top ?: 0f
        h.press(KeyEvent.KEYCODE_DPAD_DOWN); h.settle(1_200)
        h.shot("slides_movies_rows", settleMs = 1_000)
        assertTrue("slides: the hero is away (${UiProbe.values["hero-away"]})", UiProbe.values["hero-away"]?.startsWith("true") == true)
        val rowsAway = UiProbe.boxes["rows"]?.top ?: rowsOpen
        assertTrue("slides: the rows took the room ($rowsOpen to $rowsAway)", rowsAway < rowsOpen - 40 * px)
        assertTrue("slides: no pinned hero", (UiProbe.boxes["hero-pinned"]?.height ?: 0f) < 2f || UiProbe.boxes["hero-pinned"] == null)

    }

    /** Review 1.22 B-S1/S2: the hub-down badge shows beside rows only, and clears on the first answer from the hub. */
    @Test fun hubBadgeClearsWhenTheHubAnswers() {
        val h = ShotHarness()
        h.dirOverride = java.io.File(java.io.File(System.getProperty("catseye.previews") ?: "build/previews/1.17").parentFile, "1.22")
        h.state.go(Tab.HOME); h.settle(800)
        UiProbe.boxes.clear()
        h.state.sync.hubDown.value = true // simulated inside the app: the hub didn't answer twice
        h.settle(600)
        h.shot("hub_down_badge", settleMs = 800)
        assertTrue("the badge shows beside rows", UiProbe.boxes["hubdown"] != null)
        h.state.sync.hubAnswered()
        UiProbe.boxes.clear()
        h.settle(600)
        h.shot("hub_back", settleMs = 800)
        assertTrue("the badge cleared", UiProbe.boxes["hubdown"] == null && !h.state.sync.hubDown.value)
    }
}
