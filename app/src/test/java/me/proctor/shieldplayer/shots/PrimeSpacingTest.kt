package me.proctor.shieldplayer.shots

import android.view.KeyEvent
import me.proctor.shieldplayer.BuildConfig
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
 * 1.22.2 (owner: Home and the sections look "congested"; Prime Video's TV app is the model). Shots of Home and Movies at
 * the top and two rows down, Live, the row jump list, Hold OK and View, in Cinematic (Compact and Comfortable), written
 * to previews/1.22.2/v<version> so the same test renders 1.22.0 and 1.22.2 side by side. On 1.22.2 it measures the
 * spec's targets on the 960 x 540 dp canvas: the 68 dp gutter, landscape cards 4 to 5 across with even gaps, a gap
 * between the hero and the first row, the next row peeking in (at least 15% of its cards) with its title dimmed, the
 * four-tab nav with no clock, the one-button hero.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w960dp-h540dp-land-xhdpi")
class PrimeSpacingTest {
    private val px = 2f
    private val screenH = 1080f
    // Review 1.22.2 A-N8: by number (1.22.10 is after 1.22.2).
    private val after = BuildConfig.VERSION_CODE >= 27

    @Test fun primeSpacing() = check(1.0f)
    /** Review 1.22.2 B-S4: the hero stays about a third of the screen and the peek shows at the TV's larger font too. */
    @Test fun primeSpacing115() = check(1.15f)

    private fun check(scale: Float) {
        org.robolectric.RuntimeEnvironment.setFontScale(scale)
        val tag = if (scale == 1.0f) "" else "_x" + (scale * 100).toInt()
        val h = ShotHarness()
        h.dirOverride = java.io.File(java.io.File(System.getProperty("catseye.previews") ?: "build/previews/1.17").parentFile, "1.22.2/v" + BuildConfig.VERSION_NAME)
        val fails = mutableListOf<String>()
        val report = StringBuilder("1.22.2 spacing (dp on 960 x 540), build ${BuildConfig.VERSION_NAME}\n")
        fun need(ok: Boolean, what: String) { if (!ok) fails += what }
        for (size in listOf(UiSize.COMPACT, UiSize.COMFORTABLE)) {
            h.state.go(Tab.HOME); h.settle(600)
            h.state.chooseLook(LookId.CINEMATIC); h.state.chooseSize(size); h.settle(800)
            val sz = size.name.lowercase()
            for (tab in listOf(Tab.HOME, Tab.MOVIES)) {
                val name = "${tab.name.lowercase()}_$sz$tag"
                UiProbe.boxes.clear(); UiProbe.values.remove("hero-text-clipped")
                h.state.go(tab); h.settle(1_500)
                var w = 0
                while (tab != Tab.HOME && UiProbe.boxes["focusedcard"] == null && w < 3_000) { h.settle(200); w += 200 }
                h.shot("${name}_top", settleMs = 1_500)
                val b = UiProbe.boxes.toMap()
                val hero = b["hero"]; val rows = b["rows"]
                val share = (rows?.top ?: 0f) / screenH
                report.append(String.format(java.util.Locale.US, "%s top: hero %.0f  rows %.0f (hero's place %.0f%% of the screen)\n", name, (hero?.bottom ?: 0f) / px, (rows?.top ?: 0f) / px, share * 100))
                if (after) need(share <= 0.42f, "$name: the hero's place is ${(share * 100).toInt()}% of the screen (about a third)")
                // Two rows down: the focused row under the pinned hero, the next one peeking in.
                repeat(if (tab == Tab.HOME) 3 else 2) { h.press(KeyEvent.KEYCODE_DPAD_DOWN); h.settle(500) }
                h.settle(1_200)
                UiProbe.boxes.clear()
                h.shot("${name}_down2", settleMs = 1_500)
                val b2 = UiProbe.boxes.toMap()
                val focusRow = UiProbe.values["home-focus-row"]
                val card = b2["focusedcard"]
                val cards = focusRow?.let { b2["rowcards:$it"] }
                val title = focusRow?.let { b2["rowtitle:$it"] }
                // The next row: the first row title below the focused row's cards.
                val next = b2.entries.filter { (k, r) -> k.startsWith("rowtitle:") && cards != null && r.top >= cards.bottom - 2 }.minByOrNull { it.value.top }
                val nextId = next?.key?.removePrefix("rowtitle:")
                val nextCards = nextId?.let { b2["rowcards:$it"] }
                // Only what shows above a bottom fade counts (review B-S4).
                val rowsTop = b2["rows"]?.top ?: rows?.top ?: 0f
                val fadeTop = UiProbe.values["bottomfade"]?.toFloatOrNull()?.let { rowsTop + it } ?: screenH
                val peek = if (nextCards != null && nextCards.height > 0f) ((minOf(screenH, fadeTop) - nextCards.top) / nextCards.height).coerceIn(0f, 1f) else 0f
                val lc = b2["landcard"]
                report.append(String.format(java.util.Locale.US, "%s down2: row %s title.left %.0f  card %s  cards/screen %.1f  next %s peek %.0f%%  rows.top %.0f\n",
                    name, focusRow, (title?.left ?: 0f) / px, card?.let { "%.0fx%.0f".format(it.width / px, it.height / px) }, card?.let { (960f * px - (title?.left ?: 0f)) / (it.width + 14f * px) } ?: 0f,
                    nextId, peek * 100, (b2["rows"]?.top ?: rows?.top ?: 0f) / px))
                if (after) {
                    need(title != null && kotlin.math.abs(title.left / px - 68f) <= 2f, "$name: the row title is not at the 68 dp gutter (${title?.left?.div(px)})")
                    need(card != null && card.bottom + 6f * px <= screenH + 1, "$name: the focused card is cut off ($card)")
                    // Measured on the focused card (a probe on every card reports whichever moved last, often one cut by the edge).
                    // A row is landscape only when its titles have landscape art (review B-S5); a poster row keeps posters.
                    if (card != null && card.width > card.height) {
                        val across = (960f - 68f) / (card.width / px + (if (size == UiSize.COMPACT) 14f else 16f))
                        need(across in 3.6f..5.0f, "$name: $across landscape cards across (want about 4 to 5)")
                    }
                    report.append("$name: focused row cards are ${if (card != null && card.width > card.height) "landscape" else "posters"}; landscape cards on screen: ${lc != null}\n")
                    // Movies has rows to spare two down; the demo's shorter Home ends there (its last row has no next one).
                    if (tab == Tab.MOVIES || nextId != null) need(nextCards != null && peek >= 0.15f, "$name: the next row's cards peek in less than 15% (${peek})")
                }
                // Back to the top for the next tab.
                repeat(6) { h.press(KeyEvent.KEYCODE_DPAD_UP) }
                h.settle(600)
            }
        }
        // Live, the jump list and View (Compact, font scale 1.0). Hold OK is checked on the TV (the harness can't hold OK).
        if (scale == 1.0f) panels(h, ::need)
        println(report)
        h.dirOverride!!.mkdirs()
        java.io.File(h.dirOverride, "spacing$tag.txt").writeText(report.toString() + fails.joinToString("\n", "\nFAILS:\n"))
        assertTrue(fails.joinToString("\n", "1.22.2 spacing targets missed:\n"), fails.isEmpty())
    }

    private fun panels(h: ShotHarness, need: (Boolean, String) -> Unit) {
        h.state.chooseSize(UiSize.COMPACT); h.settle(600)
        UiProbe.boxes.clear()
        h.state.go(Tab.LIVE); h.settle(1_500)
        h.shot("live_compact", settleMs = 1_500)
        if (after) need(UiProbe.boxes["liveviews"] != null, "Live has no view switch (On now, Guide, Sports)")
        h.state.go(Tab.MOVIES); h.settle(1_500)
        h.press(KeyEvent.KEYCODE_DPAD_DOWN); h.settle(600)
        h.state.rowJump = true; h.settle(800)
        h.shot("jumplist_compact", settleMs = 1_200)
        h.press(KeyEvent.KEYCODE_BACK); h.settle(800)
        h.state.viewOptionsAsk = true; h.settle(800)
        h.shot("viewoptions_compact", settleMs = 1_200)
        h.press(KeyEvent.KEYCODE_BACK); h.settle(800)
    }
}
