package me.proctor.shieldplayer.preview

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 1.37 A4 check 7, the real-names review: what ships in the preview is made up. Team and league names are real by
 * design (D4) and labelled "Made-up game"; no real person, film, show, network, studio or streaming service appears,
 * and none of the debug-only test titles does.
 */
class PreviewNamesTest {
    private val forbidden = listOf(
        // Players (the made-up game once used real ones) and real people in general
        "Jokic", "Antetokounmpo", "Murray", "Lillard", "Gordon", "Mahomes", "Kelce", "Hill", "Nix", "Sutton", "Reid", "Payton",
        // Real films and shows (the debug build keeps two test titles; they must never reach the preview)
        "Night of the Living Dead", "Twilight Zone", "10331", "6357", "tt0063350",
        // Networks, studios and services
        "ESPN", "FOX", "CBS", "NBC", "ABC", "HBO", "Netflix", "Hulu", "Disney", "Peacock", "Paramount", "Prime Video", "Sky Sports",
        "TNT", "TSN", "DAZN", "BBC", "CNN", "Altitude", "Starz", "Showtime", "Warner", "Universal", "Pixar", "TMDB", "IMDb",
        // The owner's provider-world words
        "real-fixture", "stress", "demo-large",
    )

    private fun everything(): String {
        val d = PreviewCatalog.data()
        val sb = StringBuilder()
        d.live.forEach { g -> sb.append(g.category.name).append('\n'); g.channels.forEach { sb.append(it.name).append(' ').append(it.logo).append('\n') } }
        (d.movieCats + d.showCats).forEach { sb.append(it.name).append('\n') }
        d.movies.forEach { sb.append(it.name).append(' ').append(it.poster).append(' ').append(it.tmdb).append('\n'); sb.append(PreviewCatalog.movieInfo(it)).append('\n') }
        d.shows.forEach { sb.append(it.name).append(' ').append(it.plot).append(' ').append(it.tmdb).append(' ').append(it.cover).append('\n') }
        val w = java.io.StringWriter(); PreviewCatalog.writeXmltv(System.currentTimeMillis() / 1000, d.live, w); sb.append(w)
        for (u in listOf("football/nfl/scoreboard", "football/nfl/summary", "basketball/nba/scoreboard", "basketball/nba/summary"))
            sb.append(PreviewScores.answer("https://site.api.espn.com/apis/site/v2/sports/$u")).append('\n')
        return sb.toString()
    }

    @Test fun noRealPeopleTitlesOrNetworks() {
        val text = everything()
        val hits = forbidden.filter { Regex("\\b" + Regex.escape(it) + "\\b").containsMatchIn(text) }
        assertEquals("real names in the preview", emptyList<String>(), hits)
    }

    @Test fun theGameSaysItIsMadeUp() {
        val sb = PreviewScores.answer("https://site.api.espn.com/apis/site/v2/sports/football/nfl/scoreboard")!!
        assertTrue(sb.contains("\"Made-up game\""))
    }

    @Test fun artAndLogosAreOnlyTheBundledPreviewAssets() {
        val d = PreviewCatalog.data()
        val urls = d.movies.mapNotNull { it.poster } + d.shows.flatMap { listOfNotNull(it.cover, it.backdrop) } + d.live.flatMap { g -> g.channels.mapNotNull { it.logo } }
        assertTrue(urls.isNotEmpty())
        urls.forEach { assertTrue(it, it.startsWith(PreviewCatalog.A) || it.startsWith(PreviewCatalog.L)) }
        val assets = java.io.File("src/main/assets").let { if (it.exists()) it else java.io.File("app/src/main/assets") }
        urls.forEach { u -> assertTrue("$u is bundled", java.io.File(assets, u.removePrefix("asset:///")).isFile) }
    }
}
