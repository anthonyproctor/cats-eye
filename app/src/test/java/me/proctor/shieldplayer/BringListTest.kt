package me.proctor.shieldplayer

import me.proctor.shieldplayer.sync.CatalogView
import me.proctor.shieldplayer.sync.ProfileLibrary
import me.proctor.shieldplayer.sync.Profiles
import me.proctor.shieldplayer.sync.RecordStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 1.45: the checked list, and saving and undoing it in one profile's synced favorites. */
class BringListTest {
    private fun h(id: String) = BringHit(id, "Name $id", "Section")
    private fun list(vararg r: Pair<String, BringMatch>, fav: Set<String> = emptySet()) = BringList().plus(r.toList()) { it in fav }

    @Test fun orderAnswersAndRepeats() {
        var l = list("a" to BringMatch(h("1")), "b" to BringMatch(null, listOf(h("2"), h("3"))), "c" to BringMatch(null), "d" to BringMatch(h("4")), fav = setOf("4"))
        assertEquals(listOf("1"), l.toAdd) // 4 is a favorite already, b waits for an answer
        assertEquals("2 found. 1 to pick. 1 not found.", BringCopy.summary(l))
        l = l.pick(2, 1) { false }
        assertEquals("the order given", listOf("1", "3"), l.toAdd)
        assertEquals("a pick out of range changes nothing", listOf("1", "3"), l.pick(2, 9) { false }.toAdd)
        l = l.answer(3, "cc", BringMatch(h("5"))) { false }
        assertEquals("its place stays", listOf("1", "3", "5"), l.toAdd)
        l = l.keep(1, false)
        assertEquals(listOf("3", "5"), l.toAdd)
        l = l.pick(2, null) { false }
        assertEquals("skipped", listOf("5"), l.toAdd); assertEquals(0, l.open.size)
        assertEquals("the same channel twice is added once", listOf("5"), l.answer(1, "x", BringMatch(h("5"))) { false }.toAdd)
        val more = l.plus(listOf("again" to BringMatch(h("5")), "new" to BringMatch(h("6")))) { false }
        assertEquals(listOf("5", "6"), more.toAdd); assertTrue(more.version > l.version)
        val ticked = BringList().toggle(h("9")) { false }
        assertTrue(ticked.has("9")); assertFalse(ticked.toggle(h("9")) { false }.has("9"))
    }

    @Test fun neverMoreThanTwoHundred() {
        val l = BringList().plus((1..250).map { "n$it" to BringMatch(h("$it")) }) { false }
        assertEquals(200, l.rows.size); assertTrue(l.cut)
        assertEquals(200, l.plus(listOf("z" to BringMatch(h("999")))) { false }.rows.size)
    }

    private val chans = listOf("US: ESPN HD", "US: CNN HD", "US: HGTV HD", "NBC (KAAA)", "NBC (KBBB)", "TNT").mapIndexed { i, n -> Channel("${i + 1}", n, "c", i + 1, epgId = if (n.startsWith("NBC")) "nbc.$i" else null) }
    private val cat = CatalogView(chans, emptyList(), emptyList())
    private fun ch(n: String) = chans.first { it.name == n }

    @Test fun savesInOrderAfterWhatsThereAndUndoes() {
        val store = RecordStore("tv1"); val ps = Profiles(store)
        val me = ProfileLibrary(store, ps.add("One").id, cat, "acct"); val other = ProfileLibrary(store, ps.add("Two").id, cat, "acct")
        me.toggleFavorite(ch("TNT")); me.toggleFavorite(ch("US: CNN HD")); me.setFavoriteOrder(listOf(ch("US: CNN HD"), ch("TNT")))
        val keys = me.addFavorites(listOf(ch("US: HGTV HD"), ch("US: CNN HD"), ch("NBC (KBBB)"), ch("US: ESPN HD"), ch("US: HGTV HD"))).keys
        assertEquals("already there and repeats don't count", 3, keys.size)
        assertEquals("the local station comes back as itself", listOf("US: CNN HD", "TNT", "US: HGTV HD", "NBC (KBBB)", "US: ESPN HD"), me.favorites().map { it.name })
        assertEquals("only this profile", 0, other.favorites().size)
        // Another TV sees the same list in the same order.
        val two = RecordStore("tv2").also { it.merge(store.all()) }
        val there = ProfileLibrary(two, me.profileId, cat, "acct")
        assertEquals(me.favorites(), there.favorites())
        // Undo takes back only what was added, there too, and keeps a favorite added since.
        me.toggleFavorite(ch("NBC (KAAA)"))
        me.removeFavorites(keys)
        assertEquals(listOf("US: CNN HD", "TNT", "NBC (KAAA)"), me.favorites().map { it.name })
        two.merge(store.all())
        assertEquals(me.favorites(), there.favorites())
    }

    @Test fun undoOnAnEmptyProfileLeavesNothing() {
        val store = RecordStore("tv1")
        val me = ProfileLibrary(store, Profiles(store).add("One").id, cat, "acct")
        val keys = me.addFavorites(chans).keys
        assertEquals(chans.size, keys.size); assertEquals(chans.map { it.name }, me.favorites().map { it.name })
        me.removeFavorites(keys)
        assertEquals(0, me.favorites().size); assertEquals(emptyList<String>(), me.favoriteOrder())
        assertEquals(emptyList<String>(), me.addFavorites(emptyList()).keys)
        assertEquals("added again after an undo", 2, me.addFavorites(chans.take(2)).keys.size); assertEquals(2, me.favorites().size)
    }

    @Test fun copyIsPlain() {
        val all = BringCopy::class.java.declaredFields.filter { it.type == String::class.java }.map { it.isAccessible = true; it.get(null) as String } + BringCopy.PHONE_STEPS +
            listOf(BringCopy.add(1), BringCopy.add(28), BringCopy.added(0), BringCopy.added(1), BringCopy.which("x"), BringCopy.noMatch("x"), BringCopy.moreLine(3), BringCopy.pickNext(1), BringCopy.picked(0), BringCopy.clash(listOf("A")), BringCopy.added(0, 1), BringCopy.add(2, 40), BringCopy.add(0, 1), BringCopy.addedAll(28, 0, 40), BringCopy.addedAll(0, 0, 1), BringCopy.addedLine(1, 2)!!, BringCopy.addedLine(0, 2)!!, BringCopy.moreLine(3, true))
        assertTrue(all.size > 25)
        all.forEach { s ->
            assertFalse(s, s.contains('\u2013') || s.contains('\u2014'))
            assertFalse(s, Regex("(?i)\\b(import|feed|sync|match|parse|lineup)").containsMatchIn(s))
            assertTrue("short: $s", s.length <= 140)
        }
    }
}
