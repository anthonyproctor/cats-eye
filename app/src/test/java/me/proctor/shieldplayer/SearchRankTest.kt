package me.proctor.shieldplayer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 1.47, from a real box: "cnn" led with CNN International and showed no plain CNN; "espn 2" led with ESPN+ 23. */
class SearchRankTest {
    private fun ch(names: List<String>, logo: (String) -> Boolean = { true }) = names.mapIndexed { i, n -> Channel("$i", n, "c", i, if (logo(n)) "l" else null, null) }
    private fun find(q: String, chans: List<Channel>, favs: Set<String> = emptySet()): List<String> =
        SearchOrder.rows(emptyList(), emptyList(), SearchIndex(chans, emptyList(), emptyList()).search(q) { it.name in favs }.channels, { Tile.Film(it) }) {
            BrowseRow("search:live", "Channels", it.map { c -> Tile.Live(c) }, RowStyle.LIVE) }.flatMap { it.tiles }.map { (it as Tile.Live).channel.name }

    @Test fun cnn() {
        val names = listOf("CNN INTERNATIONAL", "CNN (UK)", "CNN (ES)", "Local CNN Affiliate", "CNNfn", "CNN", "US: CNN HD")
        assertEquals(listOf("CNN", "US: CNN HD", "CNN INTERNATIONAL", "CNN (UK)", "CNN (ES)", "CNNfn", "Local CNN Affiliate"), find("cnn", ch(names)))
        assertEquals("a favorite comes right after the channel itself", listOf("CNN", "CNN (ES)", "US: CNN HD"), find("CNN", ch(names), setOf("CNN (ES)")).take(3))
        assertEquals("having no logo doesn't send it to the end", "CNN", find("cnn", ch(names) { it != "CNN" }).first())
    }

    @Test fun espn2() {
        val names = listOf("ESPN+ 2", "ESPN+ 23", "ESPN+ 24", "ESPN+ 25", "ESPN+ 26", "ESPN 2 Deportes", "ESPN 2 HD")
        assertEquals(listOf("ESPN 2 HD", "ESPN+ 2", "ESPN 2 Deportes", "ESPN+ 23"), find("espn 2", ch(names)).take(4))
        assertEquals("ESPN 2 HD", find("espn2", ch(names)).first())
        assertEquals("ESPN2 4K", find("Espn 2", ch(names.dropLast(1) + "ESPN2 4K")).first())
        assertEquals("ESPN+ 2", find("espn+ 2", ch(names)).first())
    }

    /** It was found, and cut: only the first 40 that matched were kept, then ranked. */
    @Test fun rankedBeforeTheCap() {
        val many = (1..200).map { "CNN Extra $it" }
        val r = find("cnn", ch(many + listOf("My CNN Pick", "CNN")), setOf("My CNN Pick"))
        assertEquals(listOf("CNN", "My CNN Pick", "CNN Extra 1"), r.take(3))
        assertEquals(SearchIndex.CAP, r.size)
    }

    @Test fun exactTitleFirst() {
        fun m(i: Int, t: String) = Movie("$i", t, null, null, "c", 0, "mp4")
        fun s(i: Int, t: String) = Show("$i", t, null, null, null, null, null, "c", 0)
        val r = SearchIndex(emptyList(), (1..60).map { m(it, "Heat Wave $it") } + m(99, "Heat"), (1..60).map { s(it, "Heat Wave $it") } + s(99, "HEAT")).search("heat")
        assertEquals("Heat", r.movies.first().title); assertEquals("HEAT", r.shows.first().title)
    }

    @Test fun fastOnALargeLineup() {
        val idx = SearchIndex(ch((1..15_000).map { if (it % 3 == 0) "US: ESPN+ $it HD" else "Sports Network $it FHD" }), emptyList(), emptyList())
        repeat(20) { idx.search("espn 2") }
        val t = System.nanoTime(); repeat(20) { idx.search("espn 2") { false } }; val ms = (System.nanoTime() - t) / 20 / 1e6
        println("SearchRank: ${"%.2f".format(ms)} ms over 15,000 channels")
        assertTrue("query took $ms ms", ms < 50)
    }
}
