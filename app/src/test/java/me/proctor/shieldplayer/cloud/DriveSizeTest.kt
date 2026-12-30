package me.proctor.shieldplayer.cloud

import me.proctor.shieldplayer.Show
import me.proctor.shieldplayer.sync.CatalogView
import me.proctor.shieldplayer.sync.Json
import me.proctor.shieldplayer.sync.ProfileLibrary
import me.proctor.shieldplayer.sync.RecordStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Third review, L2: with Drive on, an episode list has its marks beside it and is about four times as long, on every TV of the household. What Home and a show page do with 300 of them, against 1.50's lists. */
class DriveSizeTest {
    private val shows = (1..300).map { Show("s$it", "Made-up Show $it", null, null, null, null, null, "1", 0, "$it") }
    private val codes = (1..4).flatMap { s -> (1..12).map { "s%02de%02d".format(s, it) } }
    private fun library(marked: Boolean): Pair<RecordStore, ProfileLibrary> {
        val s = RecordStore("tv"); val l = ProfileLibrary(s, SAM, CatalogView(emptyList(), emptyList(), shows), "x"); s.put("profile/$SAM", "{\"name\":\"Sam\",\"pin\":\"\"}")
        for (x in shows) { l.toggleShow(x); l.saveLatest(x, codes, 1); l.saveEpisodeList(x, codes); l.setWatched(x, codes.dropLast(3), true); l.markSeen(x, codes) }
        if (marked) for (r in s.live("p/$SAM/watched/") + s.live("p/$SAM/seen/")) { val c = Json.parseObj(r.value)!!["codes"] as List<*>; s.put(r.key, Json.obj("codes" to c, "marks" to c.associate { it as String to listOf(1_798_460_000_000L, 1) }, "all" to 1)) }
        return s to l
    }
    private fun median(n: Int = 15, f: () -> Unit): Double { repeat(6) { f() }; return List(n) { val t = System.nanoTime(); f(); (System.nanoTime() - t) / 1e6 }.sorted()[n / 2] }

    @Test fun homeAndAShowPageWith300MarkedShows() {
        val (ps, plain) = library(false); val (ms, marked) = library(true); val a = ps.live("p/$SAM/watched/").sumOf { it.value!!.length }; val b = ms.live("p/$SAM/watched/").sumOf { it.value!!.length }
        /** What Home reads of every followed show: whether there are new episodes, and whether it's all watched. */
        fun home(l: ProfileLibrary) { var n = 0; for (s in l.shows()) { n += l.newCodes(s).size; if (l.showFullyWatched(s)) n++ }; assertEquals(0, n) }
        fun page(l: ProfileLibrary) { repeat(100) { assertEquals(45, l.watchedCodes(shows[it]).size); l.seen(shows[it]) } }
        /** The same reads the way 1.50 does them, on its own lists. */
        fun old(s: RecordStore, k: String) = (s.value(k)?.get("codes") as? List<*>)?.mapNotNull { it as? String }
        val h150 = median { for (x in plain.shows()) { val k = plain.showKey(x); val latest = old(ps, "cfg/eps/$k")!!; me.proctor.shieldplayer.sync.NewEpisodes.newCodes(latest, old(ps, "p/$SAM/seen/$k")!!.toSet()); val all = old(ps, "p/$SAM/eplist/$k")!! + old(ps, "cfg/eps/$k")!!.filter { (me.proctor.shieldplayer.sync.NewEpisodes.parse(it)?.first ?: 0) > 0 }; plain.inShows(x); old(ps, "p/$SAM/watched/$k")!!.toSet().containsAll(all) } }
        val p150 = median { repeat(100) { val k = plain.showKey(shows[it]); old(ps, "p/$SAM/watched/$k")!!.toSet(); old(ps, "p/$SAM/seen/$k")!!.toSet() } }
        val h = median { home(plain) } to median { home(marked) }; val p = median { page(plain) } to median { page(marked) }; val o = median { RecordStore("x").load(ps.toJson()) } to median { RecordStore("x").load(ms.toJson()) }
        println("300 shows of 48 episodes, lists of ${a / 300} characters, with marks ${b / 300}. Home's part: 1.50 %.2f ms, now %.2f, now with marks %.2f. One show page: 1.50 %.3f ms, now %.3f, now with marks %.3f. Opening the store: %.1f ms, with marks %.1f".format(h150, h.first, h.second, p150 / 100, p.first / 100, p.second / 100, o.first, o.second))
        assertTrue("Home: $h150, $h", h.second < h150 * 1.5 + 2); assertTrue("a show page: $p150, $p", p.second < p150 * 1.5 + 2)
        // Whatever is in it, the quick way to the codes finds what the whole reading does.
        for (v in listOf("{\"codes\":[]}", "{\"codes\":[\"a]b\",\"c\"],\"marks\":{\"x\":[1,1]}}", "{\"codes\":[\"a\\\"]\",\"c\"]}", "{\"marks\":{},\"codes\":[\"z\"]}", "{ \"codes\" : [\"q\"] }", "{\"codes\":[\"a\"", "{\"codes\":{\"a\":1}}", "nonsense", "{\"codes\":[\"a\",[\"b\"],\"c\"]}")) assertEquals(v, (Json.parseObj(v)?.get("codes") as? List<*>)?.mapNotNull { it as? String }, Json.codes(v))
    }
}
