package me.proctor.shieldplayer

import java.net.URLEncoder

data class Movie(
    val id: String,
    val name: String,
    val poster: String?,
    val rating: Double?,
    val categoryId: String,
    val added: Long,
    val ext: String,
    val tmdb: String? = null, // from the list when the provider sends it; used for provider-neutral ids
) {
    val year: Int? by lazy(LazyThreadSafetyMode.PUBLICATION) { Vod.yearOf(name) }
    val title: String by lazy(LazyThreadSafetyMode.PUBLICATION) { Vod.cleanTitle(name) }
}

data class Show(
    val id: String,
    val name: String,
    val cover: String?,
    val backdrop: String?,
    val plot: String?,
    val genre: String?,
    val rating: Double?,
    val categoryId: String,
    val updated: Long,
    val tmdb: String? = null,
) {
    val year: Int? by lazy(LazyThreadSafetyMode.PUBLICATION) { Vod.yearOf(name) }
    val title: String by lazy(LazyThreadSafetyMode.PUBLICATION) { Vod.cleanTitle(name) }
}

data class Episode(
    val id: String,
    val season: Int,
    val number: Int,
    val title: String,
    val ext: String,
    val durationSec: Int?,
    val plot: String?,
    val image: String?,
)

data class SeriesInfo(val seasons: List<Int>, val episodes: Map<Int, List<Episode>>, val plot: String?, val backdrop: String?,
                      val tmdbId: String? = null, val imdbId: String? = null, val youtubeTrailer: String? = null)

data class MovieInfo(
    val plot: String?,
    val backdrop: String?,
    val durationSec: Int?,
    val genre: String?,
    val cast: String?,
    val director: String?,
    val released: String?,
    val tmdbId: String? = null, // for finding subtitles online
    val imdbId: String? = null,
    val youtubeTrailer: String? = null, // the provider's own trailer id, when sent
)

/** Xtream VOD and series parsing. Same tolerance rules as live: bad entries are dropped, not fatal. */
object Vod {
    // "Title (1991)", "Title [1991]" and "Title (2026) (FR)": the year is dropped from the title, tags like (FR) stay.
    private val yearRe = Regex("""\s*[(\[](\d{4})[)\]]""")

    fun yearOf(name: String): Int? = if (name.indexOf('(') < 0 && name.indexOf('[') < 0) null else yearRe.findAll(name).lastOrNull()?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it in 1900..2100 }
    private val multiSpace = Regex("\\s{2,}")

    fun cleanTitle(name: String): String {
        if (name.indexOf('(') < 0 && name.indexOf('[') < 0) return name.trim()
        val m = yearRe.findAll(name).lastOrNull() ?: return name.trim()
        val y = m.groupValues[1].toIntOrNull()
        if (y == null || y !in 1900..2100) return name.trim()
        return (name.removeRange(m.range)).replace(multiSpace, " ").trim().ifEmpty { name }
    }

    private fun str(v: Any?): String? = when (v) {
        null -> null
        is String -> v
        is Long -> v.toString()
        is Double -> if (v % 1.0 == 0.0) v.toLong().toString() else v.toString()
        else -> v.toString()
    }

    private fun url(v: Any?): String? {
        val s = when (v) {
            is List<*> -> v.firstOrNull { it is String && it.isNotBlank() } as? String
            else -> str(v)
        }?.trim()
        return s?.takeIf { it.startsWith("http://", true) || it.startsWith("https://", true) }
    }

    private fun rating(v: Any?): Double? = str(v)?.trim()?.toDoubleOrNull()?.takeIf { it > 0 }

    private fun list(json: String): List<Map<*, *>> {
        val root = try { MiniJson.parse(json) } catch (e: Exception) {
            throw XtreamException("The library didn't load. Try again in a minute.", "vod reply is not JSON")
        }
        return when (root) {
            is List<*> -> root.filterIsInstance<Map<*, *>>()
            is Map<*, *> -> emptyList()
            else -> emptyList()
        }
    }

    fun parseMovies(json: String): List<Movie> = list(json).mapNotNull { m ->
        val id = str(m["stream_id"])?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
        Movie(
            id = id,
            name = str(m["name"])?.trim().orEmpty().ifEmpty { "Movie $id" },
            poster = url(m["stream_icon"]) ?: url(m["cover"]),
            rating = rating(m["rating"]),
            categoryId = str(m["category_id"]) ?: Xtream.UNCATEGORIZED_ID,
            added = str(m["added"])?.toLongOrNull() ?: 0L,
            ext = str(m["container_extension"])?.trim()?.ifEmpty { null } ?: "mp4",
            tmdb = str(m["tmdb"] ?: m["tmdb_id"])?.trim()?.takeIf { it.isNotEmpty() && it != "0" },
        )
    }.distinctBy { it.id }

    fun parseShows(json: String): List<Show> = list(json).mapNotNull { m ->
        val id = str(m["series_id"])?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
        Show(
            id = id,
            name = str(m["name"])?.trim().orEmpty().ifEmpty { "Show $id" },
            cover = url(m["cover"]),
            backdrop = url(m["backdrop_path"]),
            plot = str(m["plot"])?.trim()?.ifEmpty { null },
            genre = str(m["genre"])?.trim()?.ifEmpty { null },
            rating = rating(m["rating"]),
            categoryId = str(m["category_id"]) ?: Xtream.UNCATEGORIZED_ID,
            updated = str(m["last_modified"])?.toLongOrNull() ?: 0L,
            tmdb = str(m["tmdb"] ?: m["tmdb_id"])?.trim()?.takeIf { it.isNotEmpty() && it != "0" },
        )
    }.distinctBy { it.id }

    fun parseSeriesInfo(json: String): SeriesInfo {
        val root = try { MiniJson.parse(json) as? Map<*, *> } catch (e: Exception) { null } ?: return SeriesInfo(emptyList(), emptyMap(), null, null)
        val info = root["info"] as? Map<*, *>
        val eps = HashMap<Int, MutableList<Episode>>()
        val rawEps = root["episodes"]
        val groups: List<Pair<String?, Any?>> = when (rawEps) {
            is Map<*, *> -> rawEps.entries.map { str(it.key) to it.value }
            is List<*> -> rawEps.mapIndexed { i, v -> (i + 1).toString() to v } // some panels send a list of lists
            else -> emptyList()
        }
        for ((key, v) in groups) {
            val listEps = v as? List<*> ?: continue
            for (e in listEps) {
                val m = e as? Map<*, *> ?: continue
                val id = str(m["id"])?.takeIf { it.isNotBlank() } ?: continue
                val season = str(m["season"])?.toIntOrNull() ?: key?.toIntOrNull() ?: 1
                val einfo = m["info"] as? Map<*, *>
                eps.getOrPut(season) { ArrayList() } += Episode(
                    id = id,
                    season = season,
                    number = str(m["episode_num"])?.toIntOrNull() ?: 0,
                    title = EpisodeTitle.clean(str(m["title"]), str(m["episode_num"])?.toIntOrNull() ?: 0),
                    ext = str(m["container_extension"])?.trim()?.ifEmpty { null } ?: "mp4",
                    durationSec = str(einfo?.get("duration_secs"))?.toIntOrNull()?.takeIf { it > 0 },
                    plot = str(einfo?.get("plot"))?.trim()?.ifEmpty { null },
                    image = url(einfo?.get("movie_image")),
                )
            }
        }
        val sorted = eps.mapValues { (_, l) -> l.sortedBy { it.number } }
        return SeriesInfo(sorted.keys.sorted(), sorted, str(info?.get("plot"))?.trim()?.ifEmpty { null }, url(info?.get("backdrop_path")),
            tmdbId = str(info?.get("tmdb") ?: info?.get("tmdb_id"))?.trim()?.ifEmpty { null },
            imdbId = str(info?.get("imdb") ?: info?.get("imdb_id"))?.trim()?.ifEmpty { null },
            youtubeTrailer = str(info?.get("youtube_trailer"))?.trim()?.ifEmpty { null })
    }

    fun parseMovieInfo(json: String): MovieInfo {
        val root = try { MiniJson.parse(json) as? Map<*, *> } catch (e: Exception) { null }
        val i = root?.get("info") as? Map<*, *> ?: return MovieInfo(null, null, null, null, null, null, null)
        return MovieInfo(
            plot = str(i["plot"] ?: i["description"])?.trim()?.ifEmpty { null },
            backdrop = url(i["backdrop_path"]),
            durationSec = str(i["duration_secs"])?.toIntOrNull()?.takeIf { it > 0 },
            genre = str(i["genre"])?.trim()?.ifEmpty { null },
            cast = str(i["cast"])?.trim()?.ifEmpty { null },
            director = str(i["director"])?.trim()?.ifEmpty { null },
            released = str(i["releasedate"] ?: i["release_date"])?.trim()?.ifEmpty { null },
            tmdbId = str(i["tmdb_id"] ?: i["tmdb"])?.trim()?.ifEmpty { null },
            imdbId = str(i["imdb_id"] ?: i["imdb"])?.trim()?.ifEmpty { null },
            youtubeTrailer = str(i["youtube_trailer"])?.trim()?.ifEmpty { null },
        )
    }

    private fun seg(v: String) = URLEncoder.encode(v, "UTF-8").replace("+", "%20")

    fun movieUrl(c: Credentials, id: String, ext: String) = "${c.server}/movie/${seg(c.username)}/${seg(c.password)}/${seg(id)}.${seg(ext)}"
    fun episodeUrl(c: Credentials, id: String, ext: String) = "${c.server}/series/${seg(c.username)}/${seg(c.password)}/${seg(id)}.${seg(ext)}"
}

/** Sports grouping and the adult filter, by category name. */
object Catalog {
    /** Live groups after the adult filter and the profile's lineup. A custom group keeps only channels whose own
     *  provider category is visible, so "Favourites" can't carry an adult or hidden channel past the filter (M3). */
    fun visibleLive(live: List<CategoryGroup>, showAdult: Boolean, hides: (String) -> Boolean): List<CategoryGroup> {
        fun hidden(name: String) = (!showAdult && isAdult(name)) || hides(name)
        val hiddenCats = live.filter { !ChannelEdits.isCustom(it.category.id) && hidden(it.category.name) }.map { it.category.id }.toSet()
        // The lineup hides provider sections (1.14); a custom group is never hidden by name, only emptied of hidden channels.
        return live.filter { if (ChannelEdits.isCustom(it.category.id)) showAdult || !isAdult(it.category.name) else it.category.id !in hiddenCats }
            .map { g -> if (ChannelEdits.isCustom(g.category.id)) g.copy(channels = g.channels.filter { it.categoryId !in hiddenCats }) else g }
    }

    /**
     * Movies or shows a profile may see: not in an adult category (unless the PIN let adult in) and not in a section
     * this profile hid (1.14). Every row and match is built from these (1.16.2, final-1.16.1 H1: the Top 10 row, the
     * service chips, coverage and cast matches used the whole library).
     */
    fun <T> visibleVod(cats: List<Category>, items: List<T>, showAdult: Boolean, hides: (String) -> Boolean, catOf: (T) -> String): List<T> {
        val hidden = cats.filter { (!showAdult && isAdult(it.name)) || hides(it.name) }.mapTo(HashSet()) { it.id }
        return items.filter { catOf(it) !in hidden }
    }

    /** Home's league rows, in this order. */
    val leagues = listOf("NFL", "NBA", "NHL", "MLB", "UFC", "PPV", "ESPN+")
    private val leagueRes = leagues.associateWith { Regex("(^|[^A-Z0-9])" + Regex.escape(it) + "($|[^A-Z0-9+])") }
    private val sportsWords = Regex("SPORT|SOCCER|FOOTBALL|EPL|PREMIER|MLS|SERIE A|LALIGA|LA LIGA|BUNDESLIGA|F1|FORMULA|DAZN|WNBA|AHL|OHL|QMJHL|NCAA|GOLF|TENNIS|BOXING|WWE|RUGBY|CRICKET")
    // "Adult" as a word, but not "Adult Swim" or "Young Adult"; plus XXX, porn and 18+ markers.
    private val adultRe = Regex("""(?i)(?<!young )\badults?\b(?! swim)|\bxxx\b|\bporn|18\+|\+18""")

    fun leagueOf(categoryName: String): String? {
        val n = categoryName.uppercase()
        return leagues.firstOrNull { leagueRes.getValue(it).containsMatchIn(n) }
    }

    fun isSports(categoryName: String) = leagueOf(categoryName) != null || sportsWords.containsMatchIn(categoryName.uppercase())

    fun isAdult(categoryName: String) = adultRe.containsMatchIn(categoryName)
}

/** Everything a sign-in loads. */
data class LibraryData(
    val live: List<CategoryGroup>,
    val movieCats: List<Category>,
    val movies: List<Movie>,
    val showCats: List<Category>,
    val shows: List<Show>,
)

/**
 * Living room review #15 and #21: providers send episode titles as file names ("Taken - Natalee Holloway - S01E02").
 * The show's name and the episode code come off; what's left after the code is the title, else "Episode N".
 */
object EpisodeTitle {
    private val code = Regex("""(?i)\bS\d{1,3}\s*[ .x-]?\s*E\d{1,4}\b""")

    fun clean(raw: String?, number: Int): String {
        val t = raw?.trim().orEmpty()
        val fallback = if (number > 0) "Episode $number" else "Episode"
        if (t.isEmpty()) return fallback
        val m = code.find(t) ?: return t
        val after = t.substring(m.range.last + 1).trim().trimStart('-', '\u2013', '\u2014', ':', '.', ' ', '|').trim()
        return after.ifEmpty { fallback }
    }
}
