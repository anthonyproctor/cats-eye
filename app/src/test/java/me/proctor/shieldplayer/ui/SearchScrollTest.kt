package me.proctor.shieldplayer.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** H6 (final-1.13): after a no-match query the where-to-watch footer was the list's only item, kept its place at the top, and the new rows landed above it, out of reach. */
class SearchScrollTest {
    @Test fun aNewQueryAfterNoMatchesStartsAtTheTop() {
        // "zzzq" matched nothing, so the list held only the footer; "night" brings rows back.
        assertTrue(SearchScroll.resetToTop(shownQuery = "zzzq", newQuery = "night", rowsBefore = emptyList(), rowsAfter = listOf("s:live", "s:movies")))
    }

    @Test fun anyNewQueryStartsAtTheTop() {
        assertTrue(SearchScroll.resetToTop("nig", "nigh", listOf("s:live"), listOf("s:live")))
        assertTrue(SearchScroll.resetToTop("night", "night", listOf("s:live"), listOf("s:live", "s:shows")))
    }

    @Test fun firstShowAndSameResultsKeepTheirPlace() {
        // Coming back from a details page: focus restore owns the scroll, so the first run never resets.
        assertFalse(SearchScroll.resetToTop(null, "night", emptyList(), listOf("s:live")))
        // A catalog refresh with the same query and the same rows keeps where the viewer is.
        assertFalse(SearchScroll.resetToTop("night", " night ", listOf("s:live"), listOf("s:live")))
    }
}
