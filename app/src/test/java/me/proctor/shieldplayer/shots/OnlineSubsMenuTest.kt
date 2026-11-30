package me.proctor.shieldplayer.shots

import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import me.proctor.shieldplayer.subs.SubResult
import me.proctor.shieldplayer.ui.OnlineSubsFlow
import me.proctor.shieldplayer.ui.OnlineSubsSection
import me.proctor.shieldplayer.ui.OnlineSubsUi
import me.proctor.shieldplayer.ui.UiProbe
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Owner bug (1.17): "Find online subtitles" closed the menu and the results turned up next time. Now the search runs
 * inside the open menu: a "Searching OpenSubtitles…" row, then the results with focus on the first; none found says
 * so with "Search in another language". Made-up results only, no network.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w960dp-h540dp-land-xhdpi")
class OnlineSubsMenuTest {
    private fun r(id: Long, hash: Boolean) = SubResult(id, "en", "Paper.Harbor.2026.1080p.WEB", 1200, true, hash, false, false, false)

    /** Animations off (as ShotHarness does): the searching spinner runs forever, and a running frame clock never idles. */
    private fun activity(): ComponentActivity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get().also {
        android.provider.Settings.Global.putFloat(it.contentResolver, android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 0f)
    }

    private fun idle() { repeat(10) { shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(40)) } }

    @Test fun searchStaysInTheMenuAndFocusesTheFirstResult() {
        UiProbe.on = true; UiProbe.boxes.clear(); UiProbe.focused.clear()
        var ui by mutableStateOf(OnlineSubsUi(null, emptyList(), null, onPick = {}, onSearch = {}, langName = { "English" }))
        val a = activity()
        a.setContent { Column { OnlineSubsSection(ui) } }
        idle()
        assertNull("nothing searching yet", UiProbe.boxes["subs-searching"])
        // OK on Find online subtitles: the menu stays, with the searching row in place.
        ui = OnlineSubsUi(null, emptyList(), null, onPick = {}, onSearch = null, searching = true, langName = { "English" })
        idle()
        assertNotNull("Searching OpenSubtitles… shows in the menu", UiProbe.boxes["subs-searching"])
        // Results arrive: listed right there, focus on the first (the hash match says "best match").
        ui = OnlineSubsUi(null, listOf(r(1, true), r(2, false)), null, onPick = {}, onSearch = null, langName = { "English" })
        idle()
        assertEquals(true, UiProbe.focused["subs-result-0"])
        assertEquals("English  ·  Paper.Harbor.2026.1080p.WEB  ·  best match", OnlineSubsFlow.label(r(1, true)) { "English" })
        assertEquals("Subtitles: English (OpenSubtitles)", OnlineSubsFlow.loadedToast("English"))
    }

    @Test fun noResultsSaySoAndOfferAnotherLanguage() {
        UiProbe.on = true; UiProbe.boxes.clear(); UiProbe.focused.clear()
        var asked = 0
        val a = activity()
        a.setContent { Column { OnlineSubsSection(OnlineSubsUi(OnlineSubsFlow.noneFound("English"), emptyList(), null, onPick = {}, onSearch = null,
            onOtherLanguage = { asked++ }, otherLanguageLabel = "Search in Spanish")) } }
        idle()
        assertNotNull(UiProbe.boxes["subs-status"])
        assertEquals("focus goes to Search in another language", true, UiProbe.focused["subs-other"])
        assertEquals("es", OnlineSubsFlow.nextLanguage("en", listOf("en")))
        assertEquals("en", OnlineSubsFlow.nextLanguage("de", listOf("de", "en")))
        assertTrue(asked == 0)
    }
}
