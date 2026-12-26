package me.proctor.shieldplayer.ui

import me.proctor.shieldplayer.AppState
import me.proctor.shieldplayer.BrowseRow
import me.proctor.shieldplayer.Channel
import me.proctor.shieldplayer.RowStyle
import me.proctor.shieldplayer.Tile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import androidx.compose.ui.unit.dp

/** 1.47: Grid and List as lines, one lazy item each (a row of up to 60 cards used to be a single item). */
class GridLinesTest {
    private fun row(id: String, n: Int) = BrowseRow(id, id, (0 until n).map { Tile.Live(Channel("$id$it", "Ch $it", "1", null, null, null)) }, RowStyle.entries.first())

    @Test fun aRowIsSplitIntoLines() {
        val lines = GridLines.of(listOf(row("a", 13), row("empty", 0), row("b", 6))) { 6 }
        assertEquals(listOf("a#0", "a#6", "a#12", "b#0"), lines.map { it.key })
        assertEquals(listOf(6, 6, 1, 6), lines.map { it.tiles.size })
        assertEquals(listOf(true, false, false, true), lines.map { it.first })
        assertTrue("no line holds more than its columns", GridLines.of(listOf(row("big", 2_000))) { 6 }.all { it.tiles.size <= 6 })
    }

    @Test fun everyTitleIsFoundAgain() {
        val lines = GridLines.of(listOf(row("a", 13), row("b", 100))) { 6 }
        for (i in 0 until 100) { val l = lines[GridLines.lineOf(lines, "b", i)]; assertEquals("b$i", (l.tiles[i - l.start] as Tile.Live).channel.streamId) }
        assertEquals(-1, GridLines.lineOf(lines, "gone", 0))
    }

    @Test fun focusGoesToTheNearestTitle() {
        val a = row("a", 5); val b = row("b", 5)
        fun at(k: String, r: Int, i: Int) = Triple(k, r, i)
        val key = "a|" + a.tiles[2].key; val was = at(key, 0, 2)
        assertEquals("the same title wherever it went", 0, GridLines.place(key, was, listOf(a.copy(tiles = listOf(a.tiles[2]) + (a.tiles - a.tiles[2])), b))!!.second)
        val gone = a.copy(tiles = a.tiles - a.tiles[2])
        assertEquals("gone: the one now in its place", "a|" + a.tiles[3].key, GridLines.place(key, was, listOf(gone, b))!!.third)
        assertEquals("it was the last: the new last", "a|" + a.tiles[1].key, GridLines.place(key, was, listOf(a.copy(tiles = a.tiles.take(2)), b))!!.third)
        assertEquals("the row is gone: the row in its place", "b|" + b.tiles[0].key, GridLines.place(key, was, listOf(b))!!.third)
        assertEquals("nothing left", null, GridLines.place(key, was, emptyList()))
    }

    @Test fun featuredIsShownOnce() {
        val f = row("x", 1).copy(id = "home:featured"); val a = row("a", 3)
        assertEquals(listOf("home:featured", "a"), featuredOnce(listOf(f, a)).map { it.id })
        assertEquals("already in another row", listOf("a"), featuredOnce(listOf(f.copy(tiles = a.tiles.take(1)), a)).map { it.id })
    }

    @Test fun sportsRowsKeepTheirWayIntoSportsNow() {
        val full = GridLines.of(listOf(row("live:sports", 6))) { 6 }
        assertEquals("a full last line: the card gets its own", listOf(false, true), full.map { it.allSports })
        assertEquals(listOf(true), GridLines.of(listOf(row("live:sports", 5))) { 6 }.map { it.allSports })
        val cards = GridLines.of(listOf(row(AppState.LEAGUES, 0).copy(cards = listOf("nfl", "nba")))) { 6 }
        assertTrue("Leagues stays one line of its own cards", cards.single().ownCards)
    }

    @Test fun columnsFitTheWidth() {
        // Compact, Card size S, M and L: each is its own number of cards, and a full line fills the width.
        assertEquals(listOf(8, 7, 6), listOf(83.2f, 104f, 130f).map { GridLines.columns(824f, it, 18f) })
        assertEquals("wide art", listOf(5, 4, 3), listOf(160f, 200f, 250f).map { GridLines.columns(824f, it, 18f) })
        for (w in listOf(83.2f, 104f, 130f, 200f, 250f)) {
            val n = GridLines.columns(824f, w, 18f); val line = n * w * GridLines.fill(824f, w, 18f, n) + (n - 1) * 18f
            assertTrue("$n cards take $line", line in 820f..824f)
        }
        assertEquals(1, GridLines.columns(50f, 104f, 18f))
    }

    @Test fun listKeepsALineInViewPastTheFocusedOne() {
        val s = EdgeSpec(60f)
        assertEquals(0f, s.calculateScrollDistance(200f, 50f, 400f), 0f)
        assertEquals(10f, s.calculateScrollDistance(300f, 50f, 400f), 0f)
        assertEquals(-40f, s.calculateScrollDistance(20f, 50f, 400f), 0f)
    }

    /** Card size L in Compact came out 5% over M on pages without a hero; M and S are as before. */
    @Test fun largeCardsAreLargeInCompactRows() {
        val m = RowPeek.fit(480.dp, true, 0.8f, compact = true); val l = RowPeek.fit(480.dp, true, 1f, compact = true, large = true)
        assertEquals(0.8f, m.cardScale, 0.01f)
        assertTrue("L ${l.cardScale} against M ${m.cardScale}", l.cardScale >= m.cardScale * 1.2f)
    }
}
