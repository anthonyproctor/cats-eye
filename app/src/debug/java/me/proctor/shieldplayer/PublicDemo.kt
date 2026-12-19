package me.proctor.shieldplayer

import me.proctor.shieldplayer.preview.PreviewCatalog
import java.io.Writer

/**
 * DEBUG BUILDS ONLY. Server "demo-public": the made-up preview catalog (src/main preview/PreviewCatalog, which release
 * builds show from "Look around first") plus the debug test titles that must never ship: a public-domain film for the
 * online-subtitle search, a real show title for TMDB artwork checks, and the What's new section behind a file flag.
 */
object PublicDemo {
    const val PD_ID = "pub-pd1"
    private const val D = "asset:///public/" // debug-only art (the public-domain film)

    val channels get() = PreviewCatalog.channels

    fun data(newSection: Boolean = false): LibraryData {
        val now = System.currentTimeMillis() / 1000
        // A public-domain film (1968), here so the online-subtitle search has a real title to find.
        val pd = Movie(PD_ID, "Night of the Living Dead (1968)", D + "m_night_of_the_living_dead.jpg", 7.8, "pm-fav", now - 3_600L, "mkv", tmdb = "10331")
        val tz = Show("pub-tz", "The Twilight Zone", null, null, null, "Sci-Fi & Fantasy", 8.7, "ps-all", now - 7 * 86_400L, tmdb = "6357") // a real title for TMDB artwork checks
        val extra = if (newSection) CategoryGroup(Category("p-us-wg", "US| WINTER GAMES"),
            listOf(PreviewCatalog.ch(34, "Alpine Live", "p-us-wg", null, false), PreviewCatalog.ch(35, "Ice Arena", "p-us-wg", null, false))) else null
        return PreviewCatalog.data(listOf(pd), listOf(tz), extra)
    }

    fun movieInfo(m: Movie): MovieInfo? {
        if (m.id == PD_ID) return MovieInfo(
            "A public-domain 1968 film. In this demo it plays a short clip with no subtitle track, to test finding subtitles online.",
            D + "b_night_of_the_living_dead.jpg", 96 * 60, "Horror", null, null, "1968", tmdbId = "10331", imdbId = "tt0063350",
        )
        return PreviewCatalog.movieInfo(m)
    }

    fun writeXmltv(nowSec: Long, groups: List<CategoryGroup>, out: Writer): Boolean = PreviewCatalog.writeXmltv(nowSec, groups, out)
}
