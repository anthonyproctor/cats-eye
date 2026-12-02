package me.proctor.shieldplayer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** 1.22.2: spacing, fewer tabs, Navigation timing, rows kept per tab. Pure checks and source checks. */
class Release1222Test {
    private fun src(rel: String) = listOf(File("src/main/java/me/proctor/shieldplayer"), File("app/src/main/java/me/proctor/shieldplayer")).first { it.isDirectory }.resolve(rel).readText()

    @Test fun fourTabsAndLiveOwnsGuideAndSports() {
        assertEquals(listOf(Tab.HOME, Tab.MOVIES, Tab.SHOWS, Tab.LIVE), Tab.nav)
        assertEquals(Tab.LIVE, Tab.navOf(Tab.GUIDE))
        assertEquals(Tab.LIVE, Tab.navOf(Tab.SPORTS))
        assertEquals(Tab.MOVIES, Tab.navOf(Tab.MOVIES))
        // The guide opened as a tab comes back to Live.
        assertTrue(src("AppState.kt").contains("screen = if (tab == Tab.GUIDE) Screen.Guide(Screen.Browse(Tab.LIVE)) else Screen.Browse(tab)"))
        assertTrue("Back on Sports Now goes where it was opened from, else Live", src("ui/SportsNowScreen.kt").contains("state.screen = state.sportsReturnTo ?: me.proctor.shieldplayer.Screen.Browse(Tab.LIVE)"))
    }

    @Test fun spacingTokens() {
        val c = me.proctor.shieldplayer.ui.UiSizes.COMPACT; val f = me.proctor.shieldplayer.ui.UiSizes.COMFORTABLE
        assertEquals(68f, me.proctor.shieldplayer.ui.Dims.browseGutter.value, 0f) // Prime Video's ~7% of 960
        // Landscape cards 4 to 5 across the width after the gutter, with even gaps.
        for (z in listOf(c, f)) {
            val across = (960f - 68f) / (z.landscapeW.value + z.cardGap.value)
            assertTrue("${z.size}: $across across", across in 3.6f..4.6f)
        }
        // Review B-S4: a band under the hero, small enough that the hero's place stays about a third of the screen.
        assertTrue(c.heroGap.value in 12f..20f && f.heroGap.value in 4f..12f)
    }

    @Test fun navigationEntriesAreCapped() {
        fun e(kind: ProblemLog.Kind, i: Int) = ProblemLog.Entry(i.toLong(), kind, "x$i").encode()
        val lines = (0 until 200).map { e(ProblemLog.Kind.NAVIGATION, it) } + e(ProblemLog.Kind.AUDIO, 999) + (200 until 260).map { e(ProblemLog.Kind.NAVIGATION, it) }
        val kept = ProblemLog.capNavigation(lines, 150)
        assertEquals(151, kept.size)
        assertTrue("the real problem stays", kept.any { it.contains("x999") })
        assertTrue("the newest Navigation entries stay", kept.last().contains("x259") && kept.none { it.contains("\"x0\"") })
        assertEquals("under the cap nothing changes", lines.take(10), ProblemLog.capNavigation(lines.take(10), 150))
    }

    @Test fun noHeroTrailersNoClock() {
        // Review B-N8: no hero trailer code left anywhere (Rail called it too), and no muted preview on title pages.
        for (f in listOf("ui/looks/LookParts.kt", "ui/looks/Rail.kt", "ui/looks/Cinematic.kt", "ui/looks/Pills.kt")) assertTrue(f, !src(f).contains("HeroTrailer"))
        assertTrue(!src("ui/DetailArt.kt").contains("fun TrailerPreview("))
        assertTrue(!src("ui/looks/Cinematic.kt").contains("ClockText("))
        assertTrue(!src("ui/looks/Pills.kt").contains("ClockText("))
        assertTrue(!src("ui/Browse.kt").contains("ClockText("))
        assertTrue(!src("ui/DetailScreens.kt").contains("TrailerPreview("))
    }
}

class Release1222CardArtTest {
    private fun film(id: String, title: String) = Tile.Film(Movie(id, title, null, null, "c", 0L, "mp4"))

    /** Review 1.22.2 B-S5: a row is landscape only when every one of its first ten titles has landscape art. */
    @Test fun oneCardDesignPerRow() {
        val tiles = (1..14).map { film("$it", "Film $it") }
        assertTrue(CardArt.rowLandscape(tiles) { true })
        assertTrue("one title of the first ten without art: posters", !CardArt.rowLandscape(tiles) { (it as Tile.Film).movie.id != "4" })
        assertTrue("past the first ten doesn't count", CardArt.rowLandscape(tiles) { (it as Tile.Film).movie.id != "12" })
        assertTrue("no movies or shows: not landscape", !CardArt.rowLandscape(emptyList()) { true })
    }
}
