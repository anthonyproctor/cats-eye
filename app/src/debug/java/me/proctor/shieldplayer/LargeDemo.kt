package me.proctor.shieldplayer

/**
 * DEBUG BUILDS ONLY. Server "demo-large": a made-up catalog at the size of a big real account (about 3,500
 * channels, 8,000 movies and 3,000 shows) with IPTV-style names ("US| NORTHWIND SPORTS 2 HD", "UK: Harbor Lane
 * (2019)"). Every name is generated from the word lists below; nothing comes from a real provider or catalog. For
 * speed and layout checks (CLAUDE.md, release rule 11).
 */
object LargeDemo {
    const val SERVER = "demo-large"
    const val CHANNELS = 3_500
    const val MOVIES = 8_000
    const val SHOWS = 3_000

    private val regions = listOf("US", "UK", "CA", "AU", "IE", "NZ", "DE", "FR", "ES", "IT", "NL", "PT", "IN", "AR")
    private val sections = listOf("ENTERTAINMENT", "NEWS", "SPORTS", "MOVIES", "KIDS", "DOCUMENTARY", "MUSIC", "LOCAL", "24/7", "PPV", "LIFESTYLE", "RELIGION")
    private val brandA = listOf("NORTHWIND", "BLUE HARBOR", "STARLINE", "REDROCK", "SILVERLAKE", "PINECREST", "SUNVALE", "IRONGATE", "MAPLE", "OCEANIC",
        "GRANITE", "FALCON", "CEDAR", "AURORA", "SUMMIT", "LANTERN", "COPPER", "MERIDIAN", "HARBORVIEW", "WILLOW")
    private val brandB = listOf("SPORTS", "NEWS", "ONE", "PLUS", "MAX", "PRIME", "LIVE", "CLASSIC", "ACTION", "FAMILY", "DRAMA", "COMEDY", "CINEMA", "KIDS", "WORLD")
    private val quality = listOf("HD", "FHD", "SD", "4K", "HEVC", "")
    private val adj = listOf("Silent", "Broken", "Golden", "Last", "Hidden", "Northern", "Crimson", "Quiet", "Electric", "Distant", "Wild", "Paper", "Iron",
        "Glass", "Midnight", "Winter", "Lucky", "Hollow", "Bright", "Lost")
    private val noun = listOf("Harbor", "River", "Signal", "Garden", "Engine", "Orbit", "Kingdom", "Letter", "Station", "Island", "Frontier", "Mirror", "Echo",
        "Lantern", "Bridge", "Compass", "Summit", "Voyage", "Archive", "Promise")
    private val tail = listOf("", "", "", " Returns", " Rising", " of the North", ": Origins", " II", " Protocol", " Files")
    private val genres = listOf("Action", "Comedy", "Drama", "Thriller", "Horror", "Family", "Documentary", "Sci-Fi", "Romance", "Crime", "Animation", "Western")

    private fun pick(list: List<String>, i: Int) = list[Math.floorMod(i, list.size)]

    fun data(): LibraryData {
        val liveCats = regions.flatMap { r -> sections.map { s -> "$r| $s" } }.mapIndexed { i, n -> Category("lg$i", n) }
        val channels = List(CHANNELS) { i ->
            val name = listOf(pick(regions, i * 7), "|", pick(brandA, i), pick(brandB, i / 3), if (i % 5 == 0) "${i % 9 + 1}" else "", pick(quality, i / 2))
                .filter { it.isNotEmpty() }.joinToString(" ").replace(" | ", "| ")
            Channel("lg-$i", name, liveCats[i % liveCats.size].id, i + 1, null, if (i % 2 == 0) "lg.$i" else null)
        }
        val live = liveCats.mapNotNull { c -> channels.filter { it.categoryId == c.id }.takeIf { it.isNotEmpty() }?.let { CategoryGroup(c, it) } }
        val movieCats = (genres.map { "VOD | $it" } + listOf("NEW RELEASES", "4K MOVIES", "EN | KIDS MOVIES", "TOP RATED")).mapIndexed { i, n -> Category("lm$i", n) }
        val movies = List(MOVIES) { i ->
            val title = "${pick(adj, i)} ${pick(noun, i / adj.size)}${pick(tail, i / 400)}"
            val year = 1970 + (i * 37) % 56
            Movie("lm-$i", (if (i % 4 == 0) "EN | " else "") + "$title ($year)", null, ((i * 13) % 50) / 10.0 + 5.0,
                movieCats[i % movieCats.size].id, 1_700_000_000L + i * 300L, "mkv")
        }
        val showCats = (genres.map { "SERIES | $it" } + listOf("NEW SERIES", "KIDS SERIES")).mapIndexed { i, n -> Category("ls$i", n) }
        val shows = List(SHOWS) { i ->
            val title = "The ${pick(adj, i * 3)} ${pick(noun, i / 7)}${pick(tail, i / 300)}"
            val year = 1990 + (i * 11) % 36
            Show("ls-$i", "$title ($year)", null, null, "A made-up show for the large demo catalog.", pick(genres, i), ((i * 7) % 40) / 10.0 + 6.0,
                showCats[i % showCats.size].id, 1_700_000_000L + i * 900L)
        }
        return LibraryData(live, movieCats, movies, showCats, shows)
    }
}
