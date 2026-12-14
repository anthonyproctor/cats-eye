package me.proctor.shieldplayer

import java.io.Writer
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import kotlin.math.abs

/**
 * Server "demo-public": a small, entirely made-up catalog for public screenshots. 33 invented channels (35 with the What's new
 * flag), 13 invented films and 7 invented shows. Art is drawn locally by docs/design/demo-art/make_demo_art.py; logos are the invented
 * debug demo logos or plain monograms. Nothing here comes from a provider, a league, a studio or TMDB.
 */
object PublicDemo {
    private const val A = "asset:///public/"
    private const val L = "asset:///demo_logos/"

    private val cats = listOf(
        Category("p-sports", "SPORTS"), Category("p-news", "NEWS"), Category("p-movies", "MOVIE CHANNELS"),
        Category("p-kids", "KIDS"), Category("p-music", "MUSIC"), Category("p-nature", "NATURE AND SCIENCE"),
        // 1.14 previews: country-prefixed sections (made up) for Sports Now and the prefix bulk hide.
        Category("p-us-nfl", "US| NFL GAMES"), Category("p-us-col", "US| COLLEGE SPORTS"), Category("p-us-loc", "US| LOCALS"),
        Category("p-uk-fb", "UK | FOOTBALL"), Category("p-ar-sp", "AR - SPORTS"), Category("p-ar-news", "AR - NEWS"),
        Category("p-fr-sp", "FR: SPORT"), Category("p-fr-cin", "FR: CINEMA"),
    )
    /** Debug: a file flag adds a section, to preview What's new after a refresh. */
    private val extraCat = Category("p-us-wg", "US| WINTER GAMES")

    private fun ch(n: Int, name: String, cat: String, logo: String?, archive: Boolean) =
        Channel("pub-$n", name, cat, n, logo?.let { L + it }, "pub.$n", if (archive) 1 else 0)

    val channels = listOf(
        ch(1, "Summit Sports 1", "p-sports", "sports1.png", true),
        ch(2, "Summit Sports 2", "p-sports", null, true),
        ch(3, "Fairway Golf", "p-sports", "golf.png", true),
        ch(4, "Redline Motor", "p-sports", "motor.png", true),
        ch(5, "Rink Side", "p-sports", null, true),
        ch(6, "Court Vision", "p-sports", null, false),
        ch(7, "News 24", "p-news", "news24.png", true),
        ch(8, "World Report", "p-news", "world.png", true),
        ch(9, "Metro Desk", "p-news", null, false),
        ch(10, "Weather Now", "p-news", null, false),
        ch(11, "Reel Classics", "p-movies", null, false),
        ch(12, "Midnight Matinee", "p-movies", null, false),
        ch(13, "Indie Screen", "p-movies", null, false),
        ch(14, "Kids Club", "p-kids", "kids.png", false),
        ch(15, "Cartoon Harbor", "p-kids", null, false),
        ch(16, "Little Lab", "p-kids", null, false),
        ch(17, "Hits Radio TV", "p-music", "hits.png", false),
        ch(18, "Vinyl Lounge", "p-music", null, false),
        ch(19, "Nature Channel", "p-nature", "nature.png", true),
        ch(20, "Space Science", "p-nature", "space.png", true),
        ch(21, "Ocean Deep", "p-nature", null, false),
        ch(22, "Field Guide", "p-nature", null, false),
        ch(23, "Trailhead", "p-nature", null, false),
        ch(24, "Sky Watch", "p-nature", null, false),
        ch(25, "Gridiron One", "p-us-nfl", "sports1.png", false),
        ch(26, "Gridiron Two", "p-us-nfl", null, false),
        ch(27, "Campus Sports", "p-us-col", null, false),
        ch(28, "Metro 4 Local", "p-us-loc", null, false),
        ch(29, "Pitchside UK", "p-uk-fb", null, false),
        ch(30, "Sahara Sport", "p-ar-sp", null, false),
        ch(31, "Sahara News", "p-ar-news", null, false),
        ch(32, "Canal Sport Libre", "p-fr-sp", null, false),
        ch(33, "Cin\u00E9 Lumi\u00E8re", "p-fr-cin", null, false),
        // gc-fix: event and team channels showing the made-up live game (DemoScores), for Sports Now's one card per game.
        ch(36, "NFL 01: Denver Broncos vs Kansas City Chiefs 4:25PM", "p-us-nfl", null, false),
        ch(37, "SPORTS ACTION HD", "p-sports", null, false),
        Channel("pub-38", "NFL KANSAS CITY CHIEFS", "p-us-nfl", 38, null, null, 0),
    )
    private val extraChannels = listOf(ch(34, "Alpine Live", "p-us-wg", null, false), ch(35, "Ice Arena", "p-us-wg", null, false))

    private val movieTitles = listOf(
        "Lumen Drift (2025)", "Harbor of Kites (2024)", "Ninth Inning Static (2023)", "Copperline (2025)",
        "Paper Satellites (2022)", "The Quiet Orbit (2024)", "Saltwater Ledger (2021)", "Glasshouse Hollow (2023)",
        "Northbound Lanterns (2025)", "Tidewater Cartographers (2020)", "Velvet Switchyard (2024)", "Ember Atlas (2025)",
    )
    private val plots = listOf(
        "A lighthouse keeper's daughter follows a drifting signal across a winter coast.",
        "Two rival kite makers have one summer to save the harbor festival.",
        "A minor league radio announcer starts hearing tomorrow's games.",
        "A copper mine town votes on whether to let the river back in.",
        "Students launch a paper satellite and accidentally make contact.",
        "The crew of a quiet research station counts down to the last sunrise of the year.",
        "An accountant on a fishing boat finds the ledger doesn't add up.",
        "A botanist inherits a glasshouse that grows plants from other seasons.",
        "A night train, a lost lantern and a long way home.",
        "Mapmakers chart a coastline that keeps changing overnight.",
        "A rail yard jazz band plays its last set before the line closes.",
        "An atlas that burns a little brighter every time someone gets lost.",
    )
    private val showTitles = listOf("Station Twelve Nights", "The Alder Street Files", "Overtime Kitchen", "Comet Season", "Lighthouse Radio", "Field Notes from Orion")
    private val showPlots = listOf(
        "Night shift stories from a small town fire station.", "A records clerk reopens the cases nobody filed.",
        "Line cooks compete through one very long service.", "A family of astronomers waits for the comet of the century.",
        "A pirate radio station broadcasts from an old lighthouse.", "Letters from the first garden on another planet.",
    )
    private val genres = listOf("Drama", "Mystery", "Comedy", "Family", "Adventure", "Science Fiction")

    private fun slug(t: String) = t.lowercase().map { if (it.isLetterOrDigit()) it else '_' }.joinToString("").trim('_')

    fun data(newSection: Boolean = false): LibraryData {
        val now = System.currentTimeMillis() / 1000
        val movieCats = listOf(Category("pm-new", "NEW RELEASES"), Category("pm-fav", "STAFF PICKS"), Category("pm-fr", "FR: FILMS"))
        val showCats = listOf(Category("ps-all", "SERIES"), Category("ps-ar", "AR - SERIES"))
        val movies = listOf(
            // A public-domain film (1968), here so the online-subtitle search has a real title to find.
            Movie(PD_ID, "Night of the Living Dead (1968)", A + "m_night_of_the_living_dead.jpg", 7.8, movieCats[1].id, now - 3_600L, "mkv", tmdb = "10331"),
        ) + movieTitles.mapIndexed { i, name ->
            val t = Vod.cleanTitle(name)
            Movie("pub-m$i", name, A + "m_${slug(t)}.jpg", 6.4 + (i % 7) * 0.4, movieCats[i % 2].id, now - i * 86_400L, "mkv")
        }
        val shows = showTitles.mapIndexed { i, t ->
            Show("pub-s$i", t, A + "s_${slug(t)}.jpg", A + "b_${slug(t)}.jpg", showPlots[i], genres[i], 7.0 + (i % 4) * 0.4, "ps-all", now - i * 43_200L)
        } + Show("pub-ar1", "Desert Lanterns", A + "s_comet_season.jpg", A + "b_comet_season.jpg", "A made-up drama for the prefix preview.", "Drama", 7.1, "ps-ar", now - 86_400L) +
            Show("pub-tz", "The Twilight Zone", null, null, null, "Sci-Fi & Fantasy", 8.7, "ps-all", now - 7 * 86_400L, tmdb = "6357") // debug only: a real title for TMDB artwork checks
        val frMovie = Movie("pub-fr1", "Le Phare d'Hiver (2024)", A + "m_lumen_drift.jpg", 6.9, "pm-fr", now - 2 * 86_400L, "mkv")
        val live = if (newSection) Xtream.group(cats + extraCat, channels + extraChannels) else Xtream.group(cats, channels)
        return LibraryData(live, movieCats, movies + frMovie, showCats, shows)
    }

    const val PD_ID = "pub-pd1"

    fun movieInfo(m: Movie): MovieInfo? {
        if (m.id == PD_ID) return MovieInfo(
            "A public-domain 1968 film. In this demo it plays a short clip with no subtitle track, to test finding subtitles online.",
            A + "b_night_of_the_living_dead.jpg", 96 * 60, "Horror", null, null, "1968", tmdbId = "10331", imdbId = "tt0063350",
        )
        if (!m.id.startsWith("pub-m")) return null
        val i = m.id.removePrefix("pub-m").toIntOrNull() ?: return null
        return MovieInfo(plots[i], A + "b_${slug(m.title)}.jpg", (88 + i * 4) * 60, genres[i % genres.size],
            null, null, m.year?.toString())
    }

    private val pool = mapOf(
        "p-sports" to listOf("Summit Football Live", "Rink Report", "Matchday Countdown", "Classic Rematch", "Highlights Hour", "Grand Prix Qualifying"),
        "p-news" to listOf("Morning Brief", "World This Hour", "Market Watch", "Evening Edition", "Late Desk"),
        "p-movies" to listOf("Feature Presentation", "Double Feature", "Director's Cut Night"),
        "p-kids" to listOf("Puzzle Pals", "Robot Garden", "Story Time", "The Tiny Inventors"),
        "p-music" to listOf("Countdown Twenty", "Live Session", "Vinyl Hour"),
        "p-nature" to listOf("Wild Coasts", "Under the Ice", "Night Sky Live", "The Migration", "Planet Rocks"),
    )
    /** Stream id -> (title, start in minutes from now, XMLTV category). All teams and games are made up or generic. */
    private val demoGames = mapOf(
        "pub-25" to Triple("NFL Football: Broncos at Chiefs", -50, "Football"),
        "pub-36" to Triple("NFL 01: Denver Broncos vs Kansas City Chiefs", -50, "Football"),
        "pub-37" to Triple("NFL Football : Denver Broncos at Kansas City Chiefs \u1D38\u1DA6\u1D5B\u1D49", -55, "Football"),
        "pub-26" to Triple("NFL Football: Packers vs. Bears", 25, "Football"),
        "pub-27" to Triple("NBA Basketball: Nuggets at Bucks", -40, "Basketball"), // 1.36: DemoScores' second live game
        "pub-28" to Triple("NHL Hockey: Avalanche at Stars", 40, "Ice Hockey"),
        "pub-29" to Triple("Premier League: Northfield v Harbor Town", -35, "Football"),
        "pub-30" to Triple("Desert Cup: Oasis FC v Dune United", -10, "Football"),
        "pub-32" to Triple("Grand Prix Qualifying", -15, "Motor sport"),
        "pub-34" to Triple("Downhill Final", -5, "Winter sports"),
    )
    private val stampFmt = DateTimeFormatter.ofPattern("yyyyMMddHHmmss Z").withZone(ZoneOffset.UTC)
    private fun xml(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

    /** Every channel gets a full made-up guide, starting a few hours back so past (replayable) shows are visible. */
    fun writeXmltv(nowSec: Long, groups: List<CategoryGroup>, out: Writer): Boolean {
        val start = (nowSec / 1800) * 1800 - 6 * 3600
        val end = start + 30 * 3600
        out.write("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<tv generator-info-name=\"cats-eye public demo\">\n")
        var sportsSeen = 0
        for (g in groups) for (c in g.channels) {
            val id = c.epgId ?: continue
            // 1.14: made-up games on now and starting soon, with XMLTV categories, for Sports Now and the guide filter.
            demoGames[c.streamId]?.let { (title, startMin, cat) ->
                out.write("<channel id=\"${xml(id)}\"><display-name>${xml(c.name)}</display-name></channel>\n")
                val gs = (nowSec / 60) * 60 + startMin * 60L
                fun prog(a: Long, b: Long, tt: String, cc: String?) = out.write("<programme start=\"${stampFmt.format(Instant.ofEpochSecond(a))}\" stop=\"${stampFmt.format(Instant.ofEpochSecond(b))}\" channel=\"${xml(id)}\">" +
                    "<title>${xml(tt)}</title>" + (cc?.let { "<category>${xml(it)}</category>" } ?: "") + "<desc>${xml("Made-up demo listing: $tt on ${c.name}.")}</desc></programme>\n")
                var t = start
                val filler = if (c.categoryId == "p-us-loc" || c.categoryId == "p-ar-news") listOf("Morning Brief" to "News", "Local Desk" to "News") else listOf("Matchday Countdown" to "Sports", "Highlights Hour" to "Sports")
                var k = 0
                while (t + 3600 <= gs) { val f = filler[k++ % filler.size]; prog(t, t + 3600, f.first, f.second); t += 3600 }
                if (t < gs) { prog(t, gs, filler[0].first, filler[0].second); t = gs }
                prog(gs, gs + 3 * 3600, title, cat); t = gs + 3 * 3600
                while (t < end) { val f = filler[k++ % filler.size]; prog(t, t + 3600, f.first, f.second); t += 3600 }
                continue
            }
            // Two made-up games on now, so Your Teams and its game cards have something to show in previews.
            val game = if (c.categoryId == "p-sports") listOf("NHL: Avalanche at Stars", "NBA: Nuggets at Bucks").getOrNull(sportsSeen++) else null
            out.write("<channel id=\"${xml(id)}\"><display-name>${xml(c.name)}</display-name></channel>\n")
            val titles = pool[c.categoryId] ?: pool.getValue("p-news")
            var t = start
            var k = abs(id.hashCode())
            while (t < end) {
                val title = if (game != null && nowSec in t until t + listOf(30, 60, 60, 90, 120, 30)[k % 6] * 60) game else titles[k % titles.size]
                val minutes = listOf(30, 60, 60, 90, 120, 30)[k % 6]
                val stop = t + minutes * 60
                out.write("<programme start=\"${stampFmt.format(Instant.ofEpochSecond(t))}\" stop=\"${stampFmt.format(Instant.ofEpochSecond(stop))}\" channel=\"${xml(id)}\">" +
                    "<title>${xml(title)}</title>" + (if (k % 3 == 0) "<icon src=\"${A}b_${listOf("comet_season", "copperline", "ember_atlas", "lumen_drift", "paper_satellites", "the_quiet_orbit")[k % 6]}.jpg\"/>" else "") +
                    "<desc>${xml("Made-up demo listing: $title on ${c.name}.")}</desc></programme>\n")
                t = stop
                k = k * 31 + 7
                if (k < 0) k = -k
            }
        }
        out.write("</tv>\n")
        return true
    }
}
