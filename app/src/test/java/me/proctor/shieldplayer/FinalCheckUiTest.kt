package me.proctor.shieldplayer

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Regression checks for the UI items of docs/reviews/final-1.17.md fixed after the final check. */
class FinalCheckUiTest {
    private fun src(name: String) = listOf(File("src/main/java/me/proctor/shieldplayer/ui"), File("app/src/main/java/me/proctor/shieldplayer/ui")).first { it.isDirectory }.resolve(name).readText()

    /** 1.17b M2 and M3: season chips scroll with focus in Cinematic and Rail; Pills lists every season. */
    @Test fun seasonChipsScrollAndPillsShowsEverySeason() {
        val shell = src("looks/LookShell.kt")
        val chips = shell.substring(shell.indexOf("fun SeasonChips("), shell.indexOf("fun seasonSummary("))
        assertTrue("a lazy row", chips.contains("LazyRow("))
        assertFalse("not a plain Row", Regex("""\n\s+Row\(""").containsMatchIn(chips))
        val pills = src("looks/Pills.kt")
        assertFalse(pills.contains("seasons.takeLast("))
        assertTrue(pills.contains("items(info.seasons, key = { it }) { s -> NavPill("))
        assertTrue("Rail bounds the chips so they scroll", src("looks/Rail.kt").contains("SeasonChips(m, Modifier.weight(1f))"))
    }

    /** M6: marking episodes watched drops their resume points (no "1 min left" and bar beside the check). */
    @Test fun markWatchedClearsProgress() {
        val d = src("DetailScreens.kt")
        val model = d.substring(d.indexOf("class ShowPageModel("), d.indexOf("fun rememberShowPage("))
        assertTrue(model.contains("state.setWatched(show, codes, true); clearProgress(eps)"))
        assertTrue(model.contains("if (!w) clearProgress(listOf(ep))"))
        assertTrue(model.contains("if (w) clearProgress(episodes)"))
        assertTrue(model.contains("clearProgress(all)"))
        assertTrue(model.contains("state.clearResume('e', e.id)"))
    }

    /** M7: Rail's show page puts focus on the primary pill, not the rail's Home. */
    @Test fun railShowPageFocusesThePrimaryPill() {
        val r = src("looks/Rail.kt")
        val page = r.substring(r.indexOf("override fun ShowPage("), r.indexOf("override fun MoviePage("))
        assertTrue(page.contains("LaunchedEffect(m.show.id, m.info != null) { focusPrimaryWhenPlaced(m.play) }"))
        assertTrue(r.contains("target.requestFocus(androidx.compose.ui.focus.FocusDirection.Enter)"))
    }

    /** M4: a widened Pills card without art shows one title, one badge, and no cut caption under it. */
    @Test fun widenedPillsCardShowsOneTitle() {
        val b = src("Browse.kt")
        assertTrue(b.contains("if (wideFace) { /* the wide face below covers the card */ }"))
        assertTrue(b.contains("if (badge != null && !wideFace)"))
        assertTrue(b.contains("if (progress != null && !wideFace)"))
        assertTrue("the face is opaque underneath", b.contains(".background(t.tileFocused.copy(alpha = 1f)).graphicsLayer { this.alpha = alpha }"))
        // Garage 1.17: the caption hides only while the widened face names the title itself (Looks.wideFace, LooksTest).
        assertTrue("caption hides while the face names the title", b.contains("alpha = if (inFocus && t.widenOnFocus && faceNamed) 0f else 1f"))
    }

    /** L5: Pills Home's Search and Settings are within the a11y tool's 6 px of the 48 dp touch target (44 dp, not
     *  40), and only the date gives way in the nav row, so the profile chip keeps its size and label. */
    @Test fun pillsNavTargetsKeepTheirLabels() {
        val p = src("looks/Pills.kt")
        val nav = p.substring(p.indexOf("override fun Nav("), p.indexOf("override fun HomeBackground("))
        assertFalse(nav.contains("size = 40.dp, filled = glass"))
        assertTrue(Regex("""IconCircle\(LookIcon\.SEARCH[^\n]*size = 44\.dp""").containsMatchIn(nav))
        assertTrue(Regex("""IconCircle\(LookIcon\.SETTINGS[^\n]*size = 44\.dp""").containsMatchIn(nav))
        assertFalse("no spacer competing with the date", nav.contains("Spacer(Modifier.weight(1f))"))
        assertTrue(nav.contains("modifier = Modifier.weight(1f))"))
        // Garage 1.17: the date steps down or hides; it is never clipped mid-word.
        assertFalse("the date is never clipped", nav.contains("TextOverflow.Clip"))
        assertTrue(nav.contains("firstThatFits(navDateChoices()"))
    }
}
