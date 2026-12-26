package me.proctor.shieldplayer.shots

import android.view.KeyEvent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import me.proctor.shieldplayer.AppState
import me.proctor.shieldplayer.Services
import me.proctor.shieldplayer.Tab
import me.proctor.shieldplayer.Tile
import me.proctor.shieldplayer.Updater
import me.proctor.shieldplayer.sync.Json
import me.proctor.shieldplayer.ui.MissingPanel
import me.proctor.shieldplayer.ui.OptionsMenu
import me.proctor.shieldplayer.ui.ServiceUi
import me.proctor.shieldplayer.ui.UiProbe
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 1.48: Check now always answers; a title the service doesn't have offers only Remove; "Not in your library" has its list. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w960dp-h540dp-land-xhdpi")
class Options148Test {
    @Test fun smallThingsSayWhatTheyDo() {
        val h = ShotHarness(); val s = h.state
        s.updateAnswer(Updater.Answer.Failed, asked = true); assertTrue("offline: ${s.toast}", s.toast!!.startsWith("Couldn't check"))
        s.updateAnswer(Updater.Answer.Current, asked = true); assertTrue("nothing newer: ${s.toast}", s.toast!!.startsWith("You're up to date"))
        h.settle(6_000) { s.toast == null }
        s.updateAnswer(Updater.Answer.Failed, asked = false); assertNull("the daily check stays quiet", s.toast)

        s.sync.store.put("p/${s.sync.currentProfile}/movies/m:gone", Json.obj("title" to "Gone From Here", "year" to 1999)); s.refreshProfiles()
        val row = s.rows(Tab.HOME).first { it.id == AppState.MY_MOVIES }
        val tile = row.tiles.first { s.isMissing(it) } as Tile.Film
        UiProbe.boxes.clear(); var open = true
        h.activity.setContent { if (open) OptionsMenu(s, tile, row) { open = false } }; h.step(1_000)
        val offered = UiProbe.boxes.keys.filter { it.startsWith("holdok:") }.map { it.removePrefix("holdok:") }
        assertTrue("$offered", "Remove from My Movies" in offered)
        assertFalse("nothing that can't work: $offered", offered.any { it == "Details" || it.startsWith("Play") })
        h.shotAll("missing_title_options")

        val ui = ServiceUi().apply {
            result = Services.Result(emptyMap(), mapOf("netflix" to Services.Coverage(1, 40, 40, (1..39).map { Services.Missing(it.toLong(), it % 2 == 0, "Title $it", 2000 + it) })))
            missingFor = "netflix"
        }
        h.activity.setContent { Column(Modifier.verticalScroll(rememberScrollState())) { MissingPanel(s, ui) } }; h.step(1_500)
        val first = UiProbe.boxes["missing_first"]
        assertTrue("the titles have room: $first", first != null && first.height > 60f)
        h.shotAll("not_in_your_library")
        h.keyTop(KeyEvent.KEYCODE_BACK)
        assertEquals("Back closes it", null, ui.missingFor)
    }
}
