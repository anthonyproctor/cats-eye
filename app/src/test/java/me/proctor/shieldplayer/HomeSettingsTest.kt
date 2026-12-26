package me.proctor.shieldplayer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 1.48: Settings > Home rows lists only rows that can be on Home, and each button there does something. */
class HomeSettingsTest {
    private fun row(id: String, on: Boolean = true) = CustomSetup.Row(id, on)

    @Test fun rowsCutFromHomeAreNotOffered() {
        val l = HomePlan.settingsRows(HomePlan.fullOrder(null), emptySet()).map { it.id }
        assertEquals(listOf("featured", "continue", "teams", "my_shows", "my_movies", "recent_shows", "recent_movies"), l)
        assertTrue("one this profile pinned is", "top_rated" in HomePlan.settingsRows(HomePlan.fullOrder(null), setOf("top_rated")).map { it.id })
    }

    /** Upgrade: an order saved by 1.47 has the cut rows in it, some hidden. It reads the same, and they stay in the record. */
    @Test fun anOldOrderKeepsItsPlaces() {
        val old = listOf(row("continue"), row("genre", false), row("recent_movies"), row("top_rated"), row("my_shows", false), row("featured"))
        val full = HomePlan.fullOrder(old)
        assertEquals(old, full.take(old.size))
        assertEquals(listOf("continue", "recent_movies", "my_shows", "featured", "teams", "my_movies", "recent_shows"), HomePlan.settingsRows(full, emptySet()).map { it.id })
        assertFalse(HomePlan.settingsRows(full, emptySet()).first { it.id == "my_shows" }.visible)
        assertTrue("pinned beats hidden, on Home and in the list", HomePlan.settingsRows(full, setOf("my_shows")).first { it.id == "my_shows" }.visible)
        val up = HomePlan.moveUp(full, "my_shows", emptySet())
        assertEquals("one press passes the row above it in the list, not one nobody sees", listOf("continue", "my_shows", "recent_movies", "featured"), HomePlan.settingsRows(up, emptySet()).map { it.id }.take(4))
        assertEquals(full.toSet(), up.toSet())
        assertEquals("the first can't go up", full, HomePlan.moveUp(full, "continue", emptySet()))
    }
}
