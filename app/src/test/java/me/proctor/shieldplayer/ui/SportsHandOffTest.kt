package me.proctor.shieldplayer.ui

import me.proctor.shieldplayer.BrowseRow
import me.proctor.shieldplayer.Channel
import me.proctor.shieldplayer.RowStyle
import me.proctor.shieldplayer.Tile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 1.49.2: where focus goes when the game it's on ends and its card, or the whole row, leaves. */
class SportsHandOffTest {
    private fun row(id: String, vararg ch: String) = BrowseRow(id, id, ch.map { Tile.Live(Channel(it, it, "c", null)) }, RowStyle.LIVE)
    private fun key(row: BrowseRow, i: Int) = "${row.id}|${row.tiles[i].key}"
    private val teams = row("live:teams", "a", "b", "c"); private val top = row("live:sports", "x"); private val other = row("cat:1", "a", "z")
    private fun off(old: List<BrowseRow>, new: List<BrowseRow>, i: Int = 1, focusRow: String? = "live:teams", all: Boolean = false) = sportsHandOff(focusRow, key(teams, i), all, old, new)

    @Test fun theCardInItsPlaceElseTheRowUnderIt() {
        val old = listOf(top, teams, other)
        val less = row("live:teams", "a", "c"); assertEquals("the one after it", key(less, 1), off(old, listOf(top, less, other)))
        val last = row("live:teams", "a", "b"); assertEquals("the last one's gone: the one before", key(last, 1), off(old, listOf(top, last, other), i = 2))
        assertEquals("the row's gone: the next, not the same channel somewhere far away", key(other, 0), off(old, listOf(top, other)))
        assertEquals("nothing under it: the one above", key(top, 0), off(listOf(top, teams), listOf(top)))
    }

    @Test fun nothingWhenItsStillThereOrFocusIsElsewhere() {
        val old = listOf(teams, other); val less = row("live:teams", "a", "c")
        assertNull("another card left", off(old, listOf(less, other), i = 0))
        assertNull("on the tabs, the hero or a menu", off(old, listOf(less, other), focusRow = null))
        assertNull("in another row", off(old, listOf(less, other), focusRow = "cat:1"))
        assertNull("on All sports now, which is still there", off(old, listOf(less, other), all = true))
        assertEquals("on All sports now, and the row's gone", key(other, 0), off(old, listOf(other), all = true))
    }
}
