package me.proctor.shieldplayer.sync

import me.proctor.shieldplayer.Channel
import me.proctor.shieldplayer.FavoriteOrder
import me.proctor.shieldplayer.FavoriteOrder.Move
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 1.40.1 (Anthony 2026-12-20): reorder the Home Favorite Channels row with the remote, per profile, synced. */
class FavoriteOrderTest {
    private val chans = listOf("ESPN", "CNN", "NFL Network", "HGTV", "Food").mapIndexed { i, n -> Channel("${i + 1}", n, "c", i + 1, epgId = n.lowercase()) }
    private val cat = CatalogView(chans, emptyList(), emptyList())
    private fun ch(n: String) = chans.first { it.name == n }
    private fun names(l: ProfileLibrary) = l.favorites().map { it.name }

    @Test fun movesOfferedOnlyWhereTheyChangeSomething() {
        val row = listOf("a", "b", "c", "d")
        assertEquals(listOf(Move.RIGHT), FavoriteOrder.moves(row, "a"))
        assertEquals(listOf(Move.LEFT, Move.RIGHT), FavoriteOrder.moves(row, "b"))  // front = left here
        assertEquals(listOf(Move.LEFT, Move.RIGHT, Move.FRONT), FavoriteOrder.moves(row, "c"))
        assertEquals(listOf(Move.LEFT, Move.FRONT), FavoriteOrder.moves(row, "d"))
        assertEquals(emptyList<Move>(), FavoriteOrder.moves(listOf("a"), "a"))
        assertEquals(emptyList<Move>(), FavoriteOrder.moves(row, "x"))
        assertEquals(listOf("Move left", "Move right", "Move to front"), Move.entries.map { it.label })
    }

    @Test fun applyMovesWithinTheRowAndKeepsHiddenOnesInTheirSlots() {
        val all = listOf("a", "h", "b", "c")         // h is a favorite that's hidden: not in the row
        val row = listOf("a", "b", "c")
        assertEquals(listOf("b", "h", "a", "c"), FavoriteOrder.apply(all, row, "b", Move.LEFT))
        assertEquals(listOf("a", "h", "c", "b"), FavoriteOrder.apply(all, row, "b", Move.RIGHT))
        assertEquals(listOf("c", "h", "a", "b"), FavoriteOrder.apply(all, row, "c", Move.FRONT))
        assertNull(FavoriteOrder.apply(all, row, "a", Move.LEFT))
        assertNull(FavoriteOrder.apply(all, row, "c", Move.RIGHT))
        assertNull(FavoriteOrder.apply(all, row, "a", Move.FRONT))
        assertNull(FavoriteOrder.apply(all, row, "h", Move.LEFT))
    }

    @Test fun theOrderIsSavedPerProfileAndNewFavoritesGoLast() {
        val store = RecordStore("tv1")
        val ps = Profiles(store)
        val a = ProfileLibrary(store, ps.add("Anthony").id, cat, "acct")
        val k = ProfileLibrary(store, ps.add("Kelsey").id, cat, "acct")
        listOf("ESPN", "CNN", "NFL Network").forEach { a.toggleFavorite(ch(it)); Thread.sleep(2) }
        listOf("HGTV", "Food").forEach { k.toggleFavorite(ch(it)); Thread.sleep(2) }
        assertEquals(listOf("ESPN", "CNN", "NFL Network"), names(a))
        a.setFavoriteOrder(listOf(ch("NFL Network"), ch("ESPN"), ch("CNN")))
        assertEquals(listOf("NFL Network", "ESPN", "CNN"), names(a))
        assertEquals("another profile's order is its own", listOf("HGTV", "Food"), names(k))
        Thread.sleep(2); a.toggleFavorite(ch("Food"))
        assertEquals("a new favorite joins at the end", listOf("NFL Network", "ESPN", "CNN", "Food"), names(a))
        a.toggleFavorite(ch("ESPN"))
        assertEquals("removing one keeps the rest in order", listOf("NFL Network", "CNN", "Food"), names(a))
    }

    @Test fun theOrderSyncsToAnotherTvAndKeepsKeysThisLineupLacks() {
        val one = RecordStore("tv1")
        val pid = Profiles(one).add("Anthony").id
        val a = ProfileLibrary(one, pid, cat, "acct")
        listOf("ESPN", "CNN", "NFL Network").forEach { a.toggleFavorite(ch(it)); Thread.sleep(2) }
        a.setFavoriteOrder(listOf(ch("CNN"), ch("NFL Network"), ch("ESPN")))
        val two = RecordStore("tv2")
        two.merge(one.all())
        assertEquals(listOf("CNN", "NFL Network", "ESPN"), names(ProfileLibrary(two, pid, cat, "acct")))
        // A TV whose provider has no CNN reorders what it has; CNN keeps its key in the saved order.
        val small = ProfileLibrary(two, pid, CatalogView(chans.filter { it.name != "CNN" }, emptyList(), emptyList()), "other")
        assertEquals(listOf("NFL Network", "ESPN"), names(small))
        small.setFavoriteOrder(listOf(ch("ESPN"), ch("NFL Network")))
        one.merge(two.all())
        assertEquals(listOf("ESPN", "NFL Network", "CNN"), names(a))
    }
}
