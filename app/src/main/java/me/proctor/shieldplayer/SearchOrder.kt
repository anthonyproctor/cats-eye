package me.proctor.shieldplayer

/**
 * Living room review #14 (1.17): Search showed channels first, as lettered placeholder tiles, with one channel listed
 * twice. Movies and shows now come first, then channels: one per name, ones with a logo before placeholders.
 */
object SearchOrder {
    private val spaces = Regex("\\s+")

    fun channels(found: List<Channel>): List<Channel> {
        val seen = HashSet<String>()
        val once = found.filter { seen.add(it.name.trim().lowercase().replace(Regex("\\s+"), " ")) }
        return once.filter { !it.logo.isNullOrBlank() } + once.filter { it.logo.isNullOrBlank() }
    }

    fun rows(movies: List<Movie>, shows: List<Show>, chans: List<Channel>, film: (Movie) -> Tile, live: (List<Channel>) -> BrowseRow): List<BrowseRow> {
        val seen = HashSet<String>()
        val ch = chans.filter { seen.add(it.name.trim().lowercase().replace(spaces, " ")) } // in the order given: SearchIndex ranked them
        return listOfNotNull(
            movies.takeIf { it.isNotEmpty() }?.let { BrowseRow("search:movies", "Movies", it.map(film), RowStyle.POSTER) },
            shows.takeIf { it.isNotEmpty() }?.let { BrowseRow("search:shows", "Shows", it.map { s -> Tile.Series(s) }, RowStyle.POSTER) },
            ch.takeIf { it.isNotEmpty() }?.let(live),
        )
    }
}
