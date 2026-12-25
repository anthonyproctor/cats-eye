package me.proctor.shieldplayer.sync

import me.proctor.shieldplayer.Channel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Independent review of 1.45: what's saved is what was picked, old favorites keep their places, and a TV still on 1.44 reads it all. */
class BringSavedTest {
    private fun lib(s: RecordStore, pid: String, c: List<Channel>) = ProfileLibrary(s, pid, CatalogView(c, emptyList(), emptyList()), "acct")
    private fun ch(id: String, name: String, epg: String? = null) = Channel(id, name, "c", null, epgId = epg)
    private fun start(): Pair<RecordStore, String> = RecordStore("tv").let { it to Profiles(it).add("One").id }

    /** 1.44's lookup and favorites list, as released: the first channel of a cleaned name, then the guide id. */
    private class Tv144(private val s: RecordStore, private val pid: String, private val c: List<Channel>) {
        private fun find(name: String?, epg: String?): Channel? = c.firstOrNull { NeutralId.channel(it.name) == name?.let(NeutralId::channel) } ?: c.firstOrNull { NeutralId.epg(epg) != null && NeutralId.epg(it.epgId) == NeutralId.epg(epg) }
        private val pre = "p/$pid/fav/"
        fun favorites(): List<Channel> {
            val pos = (s.value("p/$pid/favorder/list")?.get("keys") as? List<*>).orEmpty().mapNotNull { it as? String }.withIndex().associate { it.value to it.index }
            return s.live(pre).sortedWith(compareBy({ pos[it.key.removePrefix(pre)] ?: Int.MAX_VALUE }, { it.ts })).mapNotNull { r -> Json.parseObj(r.value).let { find(Json.s(it, "name"), Json.s(it, "epg")) } }.distinctBy { it.streamId }
        }
        fun toggle(x: Channel) { val k = pre + NeutralId.live(x.name, x.epgId); s.put(k, if (s.get(k)?.deleted == false) null else Json.obj("name" to x.name, "epg" to x.epgId)) }
    }

    @Test fun oldFavoritesKeepTheirPlaces() {
        val (s, pid) = start()
        val o = listOf(ch("1", "ESPN", "espn.old"), ch("2", "CNN", "cnn.old"), ch("3", "Elsewhere TV", "else.where"))
        val old = lib(s, pid, o); o.forEach { old.toggleFavorite(it); Thread.sleep(2) }; old.setFavoriteOrder(listOf(o[1], o[2], o[0]))
        val c = listOf(ch("11", "ESPN", "espn.new"), ch("12", "CNN", "cnn.new"), ch("13", "TNT", "tnt.new"))
        val l = lib(s, pid, c); val was = l.favoriteOrder()
        val done = l.addFavorites(listOf(c[0], c[2]))
        assertEquals("ESPN is a favorite already", 1, done.keys.size)
        assertEquals(listOf("CNN", "ESPN", "TNT"), l.favorites().map { it.name })
        assertEquals("the one this service lacks keeps its place too", listOf("CNN", "Elsewhere TV", "ESPN"), lib(s, pid, o).favorites().map { it.name })
        l.removeFavorites(done.keys)
        assertEquals("undo puts the order back", was, l.favoriteOrder()); assertEquals(listOf("CNN", "ESPN"), l.favorites().map { it.name })
        l.setFavoriteOrder(listOf(c[0], c[1]))
        assertEquals("and Move keeps working on them", listOf("ESPN", "CNN"), l.favorites().map { it.name })
    }

    @Test fun thePickedStationIsTheSavedOne() {
        val (s, pid) = start()
        val c = listOf(ch("1", "US: NBC HD", "a.us"), ch("2", "US: NBC HD", "b.us"), ch("3", "US: NBC FHD", "c.us"))
        val l = lib(s, pid, c)
        assertEquals(2, l.addFavorites(listOf(c[1], c[2])).keys.size); assertEquals(listOf("2", "3"), l.favorites().map { it.streamId })
        // The provider respells it: the guide id still finds it, not the station that has the old spelling.
        assertEquals(listOf("2"), lib(s, pid, listOf(ch("1", "US: NBC HD", "a.us"), ch("2", "NBC 7", "x"), ch("2", "US: NBC 4K", "b.us"))).favorites().map { it.streamId }.take(1))
    }

    /** No guide id and one cleaned name: only one can be stored in a way 1.44 can also take out, so the other is said, not swapped. */
    @Test fun twoStationsOnOneKeyAreToldNotSwapped() {
        val (s, pid) = start()
        val c = listOf(ch("1", "NBC (KAAA)"), ch("2", "NBC (KBBB)"))
        val l = lib(s, pid, c)
        val done = l.addFavorites(listOf(c[1], c[0]))
        assertEquals(1, done.keys.size); assertEquals(listOf(c[0]), done.clash); assertEquals("the first picked, as itself", listOf(c[1]), l.favorites())
        assertEquals(listOf(c[0]), l.addFavorites(listOf(c[0])).clash); assertEquals(listOf(c[1]), l.favorites())
        val twice = listOf(ch("5", "US: TNT HD", "tnt.us"), ch("6", "US: TNT FHD", "tnt.us"))
        val m = lib(s, pid, twice); m.addFavorites(listOf(twice[0]))
        assertTrue("one guide id is one channel: already there, nothing to say", m.addFavorites(listOf(twice[1])).let { it.keys.isEmpty() && it.clash.isEmpty() })
    }

    /** Saved on 1.44: every one still opens. Where two channels look alike it's now the one that was saved. */
    @Test fun savedOn144StillOpensOn145() {
        val (s, pid) = start()
        val c = listOf(ch("1", "US: ESPN FHD", "espn.us"), ch("2", "US: ESPN HD", "espn.us"), ch("3", "CNN"), ch("4", "NBC (KAAA)"), ch("5", "NBC (KBBB)"), ch("6", "HGTV", "hgtv.us"))
        val old = Tv144(s, pid, c); listOf(c[1], c[2], c[4], c[5]).forEach { old.toggle(it); Thread.sleep(2) }
        s.put("p/$pid/fav/c.gone.hgtv.us", Json.obj("name" to "Old name of HGTV", "epg" to "HGTV.us"))
        assertEquals("1.44 opened look-alikes", listOf("1", "3", "4", "6"), old.favorites().map { it.streamId })
        assertEquals(listOf("2", "3", "5", "6"), lib(s, pid, c).favorites().map { it.streamId })
        assertEquals("none lost", 0, lib(s, pid, c).favoritesMissing().size)
    }

    /** A TV on 1.44 with the same hub: reads the order, resolves as it always did, and can take any of them out. */
    @Test fun a144TvOnTheSameHubIsFine() {
        val (s, pid) = start()
        val c = listOf(ch("1", "US: ESPN HD", "espn.us"), ch("2", "US: CNN HD"), ch("3", "US: HGTV HD", "hgtv.us"), ch("4", "NBC (KAAA)"), ch("5", "NBC (KBBB)"))
        val l = lib(s, pid, c); val keys = l.addFavorites(listOf(c[2], c[4], c[0], c[1])).keys
        val other = RecordStore("tv2").also { it.merge(s.all()) }
        val old = Tv144(other, pid, c)
        assertEquals("the look-alike is 1.44's own rule, saved by hand or not", listOf("3", "4", "1", "2"), old.favorites().map { it.streamId })
        assertTrue("only 1.44's kind of key", keys.all { k -> c.any { NeutralId.live(it.name, it.epgId) == k } })
        old.favorites().forEach(old::toggle)
        assertEquals("1.44 can remove every one", 0, old.favorites().size)
        s.merge(other.all()); assertEquals("and that reaches 1.45", 0, l.favorites().size)
        old.toggle(c[1]); s.merge(other.all()); assertEquals(listOf("2"), l.favorites().map { it.streamId }); assertNotNull(l)
    }
}
