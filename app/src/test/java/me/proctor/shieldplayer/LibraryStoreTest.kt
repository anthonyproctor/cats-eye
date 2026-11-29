package me.proctor.shieldplayer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LibraryStoreTest {
    private class MapKV : KeyValue {
        val map = HashMap<String, String>()
        override fun get(key: String) = map[key]
        override fun put(key: String, value: String) { map[key] = value }
    }

    @Test fun favoritesToggleAndPersist() {
        val kv = MapKV()
        val a = LibraryStore(kv, "acct")
        assertTrue(a.toggleFavorite("1"))
        assertTrue(a.toggleFavorite("2"))
        assertEquals(listOf("1", "2"), a.favorites())
        assertFalse(a.toggleFavorite("1"))
        assertEquals(listOf("2"), a.favorites())
        // A fresh store on the same storage sees the same list.
        assertEquals(listOf("2"), LibraryStore(kv, "acct").favorites())
        assertTrue(LibraryStore(kv, "acct").isFavorite("2"))
    }

    @Test fun recentsAreNewestFirstDedupedAndCapped() {
        val s = LibraryStore(MapKV(), "acct")
        for (i in 1..12) s.addRecent("$i")
        assertEquals((12 downTo 3).map { "$it" }, s.recents())
        assertEquals(LibraryStore.MAX_RECENTS, s.recents().size)
        s.addRecent("5")
        assertEquals("5", s.recents()[0])
        assertEquals(1, s.recents().count { it == "5" })
        assertEquals(10, s.recents().size)
    }

    @Test fun accountsAreSeparate() {
        val kv = MapKV()
        LibraryStore(kv, "a").toggleFavorite("1")
        LibraryStore(kv, "a").addRecent("1")
        assertTrue(LibraryStore(kv, "b").favorites().isEmpty())
        assertTrue(LibraryStore(kv, "b").recents().isEmpty())
    }

    @Test fun accountKeyIsStableAndHidesLogin() {
        val k = LibraryStore.accountKey("http://example.invalid:8080", "fakeuser")
        assertEquals(k, LibraryStore.accountKey("http://example.invalid:8080", "fakeuser"))
        assertNotEquals(k, LibraryStore.accountKey("http://example.invalid:8080", "other"))
        assertFalse(k.contains("fakeuser"))
        assertEquals(16, k.length)
    }

    @Test fun emptyStorageIsEmpty() {
        val s = LibraryStore(MapKV(), "x")
        assertTrue(s.favorites().isEmpty())
        assertTrue(s.recents().isEmpty())
    }
}

class ResumeStoreTest {
    private class MapKV : KeyValue {
        val map = HashMap<String, String>()
        override fun get(key: String) = map[key]
        override fun put(key: String, value: String) { map[key] = value }
    }

    @Test fun saveGetAndClear() {
        val s = ResumeStore(MapKV(), "a")
        s.save(ResumePoint('m', "1", null, 600_000, 6_000_000, 10))
        assertEquals(600_000L, s.get('m', "1")!!.positionMs)
        assertEquals(0.1f, s.get('m', "1")!!.progress, 0.001f)
        s.save(ResumePoint('m', "1", null, 5_800_000, 6_000_000, 20)) // past 95% = finished
        assertEquals(null, s.get('m', "1"))
        s.save(ResumePoint('m', "2", null, 10_000, 6_000_000, 30))    // under 30 s = not started
        assertEquals(null, s.get('m', "2"))
    }

    @Test fun continueWatchingNewestFirstOnePerSeries() {
        val s = ResumeStore(MapKV(), "a")
        s.save(ResumePoint('e', "e1", "show", 100_000, 2_000_000, 1))
        s.save(ResumePoint('m', "m1", null, 100_000, 2_000_000, 2))
        s.save(ResumePoint('e', "e2", "show", 200_000, 2_000_000, 3))
        val cw = s.continueWatching()
        assertEquals(listOf("e2", "m1"), cw.map { it.id })
        s.remove('m', "m1")
        assertEquals(listOf("e2"), s.continueWatching().map { it.id })
    }

    @Test fun pin() {
        assertTrue(PinHash.isValidPin("0420"))
        assertFalse(PinHash.isValidPin("42"))
        assertFalse(PinHash.isValidPin("12a4"))
        val h = PinHash.hash("1234", "salt")
        assertEquals(h, PinHash.hash("1234", "salt"))
        assertFalse(h == PinHash.hash("1235", "salt"))
        assertFalse(h == PinHash.hash("1234", "other"))
        assertFalse(h.contains("1234"))
    }
}

class MyListTest {
    private class MapKV : KeyValue {
        val map = HashMap<String, String>()
        override fun get(key: String) = map[key]
        override fun put(key: String, value: String) { map[key] = value }
    }

    @Test fun addRemoveNewestFirstPerAccountAndSeparateFromFavorites() {
        val kv = MapKV()
        val a = LibraryStore(kv, "a")
        assertTrue(a.toggleMyList("m:1"))
        assertTrue(a.toggleMyList("s:9"))
        assertEquals(listOf("s:9", "m:1"), a.myList())
        assertTrue(LibraryStore(kv, "a").inMyList("m:1"))
        assertFalse(a.toggleMyList("m:1"))
        assertEquals(listOf("s:9"), a.myList())
        assertTrue(LibraryStore(kv, "b").myList().isEmpty())   // per account
        assertTrue(a.favorites().isEmpty())                     // live favorites untouched
        a.toggleFavorite("live1")
        assertEquals(listOf("s:9"), a.myList())
    }
}
