package me.proctor.shieldplayer

import org.junit.Assert.assertEquals
import org.junit.Test

class RowNamesTest {
    private fun row(id: String, title: String, sec: String? = null) = BrowseRow(id, title, emptyList(), RowStyle.POSTER, section = sec?.let { 'm' to it })

    @Test fun appRowNeverSharesAProviderName() {
        val out = RowNames.distinct(listOf(row("movies:new", "New Releases"), row("vcat:1", "NEW RELEASES".titleCase(), "NEW RELEASES"), row("vcat:2", "Action", "ACTION")))
        assertEquals(listOf("New Releases (all sections)", "New Releases", "Action"), out.map { it.title })
        assertEquals(out.map { it.title.lowercase() }.distinct().size, out.size)
    }

    @Test fun moviesRowIsRecentlyAdded() {
        // The app's own newest-by-date row reads "Recently Added", so the provider's "New Releases" stands alone.
        val src = java.io.File("src/main/java/me/proctor/shieldplayer/AppState.kt").readText()
        assert(src.contains("BrowseRow(\"movies:new\", \"Recently Added\""))
    }

    @Test fun providerDuplicatesAreNumbered() {
        val out = RowNames.distinct(listOf(row("vcat:1", "Sports", "SPORTS"), row("vcat:2", "Sports", "SPORTS ")))
        assertEquals(listOf("Sports", "Sports 2"), out.map { it.title })
    }

    @Test fun nothingChangesWithoutAClash() {
        val rows = listOf(row("continue", "Continue Watching"), row("movies:new", "Recently Added"), row("vcat:1", "Drama", "DRAMA"))
        assertEquals(rows, RowNames.distinct(rows))
    }
}
