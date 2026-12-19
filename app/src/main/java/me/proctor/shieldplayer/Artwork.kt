package me.proctor.shieldplayer

import android.content.Context
import android.util.Log
import me.proctor.shieldplayer.sync.Json
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * TMDB artwork and details: clear logos, large backdrops, episode stills, cast, content rating, runtime and
 * trailers. One request per title (append_to_response), one per season, cached on disk for a week.
 * The key is typed in Settings or on the setup page and stays on this device. Never logged: only paths are.
 */
object Tmdb {
    private const val API = "https://api.themoviedb.org/3"
    private const val IMG = "https://image.tmdb.org/t/p/"
    private const val TTL = 7L * 24 * 3_600_000
    /** TMDB answers are a few KB to ~100 KB; anything past this is refused, never buffered whole (M8). */
    const val MAX_BODY = 1024 * 1024
    /** Reads a TMDB or ESPN answer, or null past [MAX_BODY]. */
    fun body(input: java.io.InputStream): String? = me.proctor.shieldplayer.game.EspnHttp.readCapped(input, MAX_BODY)

    data class Person(val name: String, val role: String?, val photo: String?, val id: String? = null)
    data class Video(val key: String, val site: String, val type: String, val official: Boolean, val lang: String?, val published: String?)
    data class Details(
        val id: String, val logo: String?, val backdrop: String?, val poster: String?, val overview: String?,
        val year: Int?, val runtimeMin: Int?, val rating: String?, val genres: List<String>, val cast: List<Person>,
        val videos: List<Video>, val seasons: Int?,
        /** 1.16: the IMDb id (movies: imdb_id; shows: external_ids), for the IMDb rating. Checked shape only. */
        val imdbId: String? = null,
        /** Garage 1.17: [backdrop] is one TMDB marks as text-free (no language), so our own title can go over it. */
        val backdropTextless: Boolean = false,
    )
    data class Still(val season: Int, val episode: Int, val still: String?, val name: String?, val runtimeMin: Int?)

    // ---------------------------------------------------------------- key

    private fun sp(ctx: Context) = ctx.getSharedPreferences("tmdb", Context.MODE_PRIVATE)
    fun hasKey(ctx: Context) = !sp(ctx).getString("key", null).isNullOrBlank()
    /** For Where to watch (same key, same rules: never logged). */
    internal fun key(ctx: Context): String? = sp(ctx).getString("key", null)?.takeIf { it.isNotBlank() }
    /** A v3 API key (32 hex) or a v4 read access token (a long JWT). */
    fun setKey(ctx: Context, key: String?) { sp(ctx).edit().putString("key", key?.trim()?.takeIf { it.isNotEmpty() }).apply() }
    fun validKeyShape(key: String) = key.trim().let { Regex("[0-9a-fA-F]{32}").matches(it) || (it.startsWith("eyJ") && it.count { c -> c == '.' } == 2 && it.length > 60) }
    /** For the About screen and the test report: how many API requests this device has made. */
    fun callCount(ctx: Context) = sp(ctx).getInt("calls", 0)

    // ---------------------------------------------------------------- images

    /** Light mode asks for smaller files. Logos are PNG with transparency. */
    fun backdrop(path: String?, light: Boolean) = path?.let { IMG + (if (light) "w780" else "w1280") + it }
    fun original(path: String?) = path?.let { IMG + "original" + it }
    fun logo(path: String?) = path?.let { IMG + "w500" + it }
    fun still(path: String?, light: Boolean) = path?.let { IMG + (if (light) "w300" else "w780") + it }
    fun face(path: String?) = path?.let { IMG + "w185" + it }
    /** 1.24.1: a card's poster when the TV service has none. Only a plain TMDB path ("/abc.jpg") is used. */
    fun poster(path: String?, light: Boolean) = path?.takeIf { posterPath(it) }?.let { IMG + (if (light) "w185" else "w342") + it }
    fun posterPath(p: String) = Regex("/[A-Za-z0-9_-]+\\.(jpg|jpeg|png|webp)").matches(p)

    // ---------------------------------------------------------------- requests

    private fun get(ctx: Context, path: String, query: String = ""): String? {
        if (!me.proctor.shieldplayer.preview.NetGate.allowed("tmdb")) return null
        val key = sp(ctx).getString("key", null)?.takeIf { it.isNotBlank() } ?: return null
        val bearer = key.startsWith("eyJ")
        val url = "$API$path?" + listOfNotNull(query.ifEmpty { null }, if (bearer) null else "api_key=" + URLEncoder.encode(key, "UTF-8")).joinToString("&")
        val c = URL(url).openConnection() as HttpURLConnection
        return try {
            c.connectTimeout = 8_000; c.readTimeout = 12_000
            if (bearer) c.setRequestProperty("Authorization", "Bearer $key")
            c.setRequestProperty("Accept", "application/json")
            AppAgent.on(c) // TMDB: never the device model (M2)
            val n = sp(ctx).getInt("calls", 0) + 1
            sp(ctx).edit().putInt("calls", n).apply()
            Log.i("CatsEyeTmdb", "call #$n $path") // the path only: never the key
            if (c.responseCode != 200) { ErrorLog.add("tmdb", "HTTP ${c.responseCode}"); c.discardBody(); null }
            else c.inputStream.use { body(it) } ?: run { ErrorLog.add("tmdb", "answer too big"); null }
        } catch (e: Exception) { ErrorLog.add("tmdb", e.javaClass.simpleName); null } finally { c.disconnect() }
    }

    private fun cached(ctx: Context, name: String, fetch: () -> String?): String? {
        val dir = File(ctx.cacheDir, "tmdb").apply { mkdirs() }
        val f = File(dir, name.replace(Regex("[^a-zA-Z0-9._-]"), "_") + ".json")
        if (f.isFile && System.currentTimeMillis() - f.lastModified() < TTL) return f.readText()
        val body = fetch() ?: return f.takeIf { it.isFile }?.readText() // stale beats nothing
        runCatching { f.writeText(body) }
        trim(dir)
        return body
    }

    // The JSON cache is bounded like the image cache: anything past the TTL, then oldest first past the budget.
    const val CACHE_BYTES = 8L * 1024 * 1024
    const val CACHE_FILES = 600
    @Volatile private var lastTrim = 0L
    /** 1.19: to the current caps now (StorageGuard). */
    fun trimNow(ctx: Context) { lastTrim = 0L; trim(File(ctx.cacheDir, "tmdb")) }
    private fun trim(dir: File) {
        val now = System.currentTimeMillis()
        if (now - lastTrim < 60_000) return
        lastTrim = now
        val files = dir.listFiles().orEmpty().filter { it.isFile }
        trimPlan(files.map { DiskTrim.Entry(it.name, it.length(), it.lastModified()) }, now).forEach { n -> runCatching { File(dir, n).delete() } }
    }
    /** Pure: which files go. Past [TTL] x4 (stale copies are kept a while as a fallback), then bytes, then count. */
    fun trimPlan(files: List<DiskTrim.Entry>, now: Long, bytes: Long = StorageGuard.caps.tmdbBytes, count: Int = StorageGuard.caps.tmdbFiles): List<String> {
        val out = DiskTrim.plan(files, bytes, TTL * 4, now).toMutableSet()
        val left = files.filter { it.name !in out }.sortedByDescending { it.usedAt }
        if (left.size > count) left.drop(count).forEach { out += it.name }
        return out.toList()
    }

    // ---------------------------------------------------------------- people (1.10: "In this episode" on pause)

    /** The cast of one episode: the regulars, then that episode's guest stars. One cached request. */
    fun episodeCast(ctx: Context, tvId: String, season: Int, episode: Int, lang: String = "en"): List<Person> {
        if (!hasKey(ctx) || !tvId.all { it.isDigit() }) return emptyList()
        val body = cached(ctx, "tv-$tvId-s$season-e$episode-credits-$lang") { get(ctx, "/tv/$tvId/season/$season/episode/$episode/credits", "language=$lang-US") } ?: return emptyList()
        return parseEpisodeCredits(body)
    }

    /** Everything a person has been in (movies and TV), for matching against the library. One cached request. */
    fun personCredits(ctx: Context, personId: String, lang: String = "en"): List<CastMatch.Credit> {
        if (!hasKey(ctx) || !personId.all { it.isDigit() } || personId.isEmpty()) return emptyList()
        val body = cached(ctx, "person-$personId-credits-$lang") { get(ctx, "/person/$personId/combined_credits", "language=$lang-US") } ?: return emptyList()
        return parsePersonCredits(body)
    }

    fun parseEpisodeCredits(body: String, limit: Int = 16): List<Person> {
        val m = Json.parseObj(body) ?: return emptyList()
        fun list(k: String) = (m[k] as? List<*>).orEmpty().filterIsInstance<Map<*, *>>().map { c ->
            Person(Json.s(c, "name") ?: "", Json.s(c, "character")?.takeIf { it.isNotBlank() }, Json.s(c, "profile_path"), (c["id"] as? Number)?.toLong()?.toString())
        }
        return (list("cast") + list("guest_stars")).filter { it.name.isNotEmpty() }.distinctBy { it.id ?: it.name }.take(limit)
    }

    fun parsePersonCredits(body: String): List<CastMatch.Credit> {
        val m = Json.parseObj(body) ?: return emptyList()
        return (m["cast"] as? List<*>).orEmpty().filterIsInstance<Map<*, *>>().mapNotNull { c ->
            val tv = Json.s(c, "media_type") == "tv"
            val title = Json.s(c, if (tv) "name" else "title") ?: return@mapNotNull null
            val date = Json.s(c, if (tv) "first_air_date" else "release_date")
            CastMatch.Credit(tv, (c["id"] as? Number)?.toLong()?.toString(), title, date?.take(4)?.toIntOrNull())
        }
    }

    /** Finds the TMDB id from a title and year when the provider didn't send one (one search request). */
    private fun search(ctx: Context, tv: Boolean, title: String, year: Int?): String? {
        val clean = title.replace(Regex("""\s*\((19|20)\d\d\)\s*$"""), "").replace(Regex("""^[A-Z]{2,3}\s*[|:-]\s*"""), "").trim()
        val body = cached(ctx, "search-${if (tv) "tv" else "movie"}-$clean-${year ?: ""}") {
            get(ctx, if (tv) "/search/tv" else "/search/movie", "query=" + URLEncoder.encode(clean, "UTF-8") + (year?.let { if (tv) "&first_air_date_year=$it" else "&year=$it" } ?: ""))
        } ?: return null
        return ((Json.parseObj(body)?.get("results") as? List<*>)?.firstOrNull() as? Map<*, *>)?.get("id")?.let { (it as? Number)?.toLong()?.toString() }?.takeIf { WatchData.validId(it) }
    }

    // ---------------------------------------------------------------- 1.22 review B-B1: details already looked up, in memory

    /** The key [peek] and [remember] use for one title: kind, the provider's TMDB id (or none), title and year. */
    fun peekKey(tv: Boolean, tmdbId: String?, title: String, year: Int?) = "${if (tv) "tv" else "m"}|${tmdbId.orEmpty()}|$title|${year ?: ""}"

    private val recent = object : LinkedHashMap<String, Details>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Details>?) = size > PEEK_MAX
    }
    const val PEEK_MAX = 200

    /** Details this run already looked up for [key], at once (no disk, no network), else null. */
    fun peek(key: String): Details? = synchronized(recent) { recent[key] }

    /** Keeps [d] for [peek] (at most [PEEK_MAX] titles, least recently used dropped). */
    fun remember(key: String, d: Details?) {
        if (d == null) return
        synchronized(recent) { recent[key] = d }
        CardArt.learn(key, d.backdrop) // 1.22.2: which titles have landscape art, for the browse rows
    }

    fun peekSize() = synchronized(recent) { recent.size }

    /** A backdrop sized for a row card (w780; Light mode w300). */
    fun cardBackdrop(path: String?, light: Boolean) = path?.let { IMG + (if (light) "w300" else "w780") + it }

    fun movie(ctx: Context, tmdbId: String?, title: String, year: Int?, lang: String = "en"): Details? {
        if (!hasKey(ctx)) return null
        // A provider-sent id goes into a path only as a plain number (1.11 threat check M10); otherwise search by title.
        val id = tmdbId?.takeIf { WatchData.validId(it) } ?: search(ctx, false, title, year) ?: return null
        val body = cached(ctx, "movie-$id-$lang") {
            get(ctx, "/movie/$id", "language=$lang-US&append_to_response=images,videos,credits,release_dates&include_image_language=$lang,null&include_video_language=$lang,null")
        } ?: return null
        return parse(body, tv = false, lang)
    }

    fun show(ctx: Context, tmdbId: String?, title: String, year: Int?, lang: String = "en"): Details? {
        if (!hasKey(ctx)) return null
        // A provider-sent id goes into a path only as a plain number (1.11 threat check M10); otherwise search by title.
        val id = tmdbId?.takeIf { WatchData.validId(it) } ?: search(ctx, true, title, year) ?: return null
        val body = cached(ctx, "tv-$id-$lang") {
            get(ctx, "/tv/$id", "language=$lang-US&append_to_response=images,videos,aggregate_credits,content_ratings,external_ids&include_image_language=$lang,null&include_video_language=$lang,null")
        } ?: return null
        return parse(body, tv = true, lang)
    }

    fun season(ctx: Context, tvId: String, season: Int, lang: String = "en"): List<Still> {
        if (!hasKey(ctx) || !WatchData.validId(tvId)) return emptyList()
        val body = cached(ctx, "tv-$tvId-s$season-$lang") { get(ctx, "/tv/$tvId/season/$season", "language=$lang-US") } ?: return emptyList()
        return parseSeason(body)
    }

    // ---------------------------------------------------------------- parsing (pure, unit tested)

    fun parse(body: String, tv: Boolean, lang: String = "en"): Details? {
        val m = Json.parseObj(body) ?: return null
        val id = (m["id"] as? Number)?.toLong()?.toString() ?: return null
        val images = m["images"] as? Map<*, *>
        val logos = (images?.get("logos") as? List<*>).orEmpty().filterIsInstance<Map<*, *>>()
        // Logo: this language first, then language-free; PNG (transparent) over SVG; then the best voted.
        val logo = logos.sortedWith(compareBy<Map<*, *>>({ if (Json.s(it, "iso_639_1") == lang) 0 else if (Json.s(it, "iso_639_1") == null) 1 else 2 },
            { if (Json.s(it, "file_path")?.endsWith(".svg") == true) 1 else 0 }, { -((it["vote_average"] as? Number)?.toDouble() ?: 0.0) }))
            .firstOrNull()?.let { Json.s(it, "file_path") }
        val backs = (images?.get("backdrops") as? List<*>).orEmpty().filterIsInstance<Map<*, *>>()
        // Backdrop: a text-free one reads best behind a logo.
        val textless = backs.firstOrNull { Json.s(it, "iso_639_1") == null }?.let { Json.s(it, "file_path") }
        val backdrop = textless ?: Json.s(m, "backdrop_path")
        val date = Json.s(m, if (tv) "first_air_date" else "release_date")
        val credits = (m[if (tv) "aggregate_credits" else "credits"] as? Map<*, *>)?.get("cast") as? List<*>
        val cast = credits.orEmpty().filterIsInstance<Map<*, *>>().take(12).map { c ->
            val role = Json.s(c, "character") ?: ((c["roles"] as? List<*>)?.firstOrNull() as? Map<*, *>)?.let { Json.s(it, "character") }
            Person(Json.s(c, "name") ?: "", role?.takeIf { it.isNotBlank() }, Json.s(c, "profile_path"), (c["id"] as? Number)?.toLong()?.toString())
        }.filter { it.name.isNotEmpty() }
        val videos = ((m["videos"] as? Map<*, *>)?.get("results") as? List<*>).orEmpty().filterIsInstance<Map<*, *>>().mapNotNull { v ->
            Video(Json.s(v, "key") ?: return@mapNotNull null, Json.s(v, "site") ?: "", Json.s(v, "type") ?: "", v["official"] as? Boolean ?: false,
                Json.s(v, "iso_639_1"), Json.s(v, "published_at"))
        }
        val rating = if (tv) {
            ((m["content_ratings"] as? Map<*, *>)?.get("results") as? List<*>).orEmpty().filterIsInstance<Map<*, *>>()
                .firstOrNull { Json.s(it, "iso_3166_1") == "US" }?.let { Json.s(it, "rating") }
        } else {
            ((m["release_dates"] as? Map<*, *>)?.get("results") as? List<*>).orEmpty().filterIsInstance<Map<*, *>>()
                .firstOrNull { Json.s(it, "iso_3166_1") == "US" }?.let { r -> (r["release_dates"] as? List<*>).orEmpty().filterIsInstance<Map<*, *>>()
                    .mapNotNull { Json.s(it, "certification")?.takeIf { c -> c.isNotBlank() } }.firstOrNull() }
        }
        val runtime = if (tv) ((m["episode_run_time"] as? List<*>)?.firstOrNull() as? Number)?.toInt() else (m["runtime"] as? Number)?.toInt()
        return Details(id, logo, backdrop, Json.s(m, "poster_path"), Json.s(m, "overview")?.takeIf { it.isNotBlank() },
            date?.take(4)?.toIntOrNull(), runtime?.takeIf { it > 0 }, rating?.takeIf { it.isNotBlank() },
            (m["genres"] as? List<*>).orEmpty().mapNotNull { (it as? Map<*, *>)?.let { g -> Json.s(g, "name") } }, cast, videos,
            (m["number_of_seasons"] as? Number)?.toInt(),
            (if (tv) (m["external_ids"] as? Map<*, *>)?.let { Json.s(it, "imdb_id") } else Json.s(m, "imdb_id"))?.takeIf { Imdb.validId(it) },
            backdropTextless = textless != null)
    }

    fun parseSeason(body: String): List<Still> {
        val m = Json.parseObj(body) ?: return emptyList()
        return (m["episodes"] as? List<*>).orEmpty().filterIsInstance<Map<*, *>>().mapNotNull { e ->
            Still((e["season_number"] as? Number)?.toInt() ?: return@mapNotNull null, (e["episode_number"] as? Number)?.toInt() ?: return@mapNotNull null,
                Json.s(e, "still_path"), Json.s(e, "name"), (e["runtime"] as? Number)?.toInt())
        }
    }
}

/** Trailers: the provider's own YouTube id first, else TMDB's: YouTube trailers, official first, your language first. */
object Trailers {
    fun pick(providerYoutube: String?, videos: List<Tmdb.Video>, lang: String = "en"): String? {
        providerYoutube?.let { youtubeId(it) }?.let { return it }
        return videos.filter { it.site.equals("YouTube", true) && it.type.equals("Trailer", true) && youtubeId(it.key) != null }
            .sortedWith(compareBy<Tmdb.Video>({ if (it.official) 0 else 1 }, { if (it.lang == lang) 0 else if (it.lang == null) 1 else 2 })
                .thenByDescending { it.published ?: "" })
            .firstOrNull()?.key?.let { youtubeId(it) }
    }

    /** A bare 11-character id, or an id pulled from a YouTube link. Anything else is ignored. */
    fun youtubeId(s: String): String? {
        val t = s.trim()
        if (Regex("[A-Za-z0-9_-]{11}").matches(t)) return t
        return Regex("""(?:youtu\.be/|[?&]v=|/embed/|/shorts/)([A-Za-z0-9_-]{11})""").find(t)?.groupValues?.get(1)
    }
}

/** Team logos and records for game cards, from ESPN's public site API. Cached for 12 hours. */
object Espn {
    data class Team(val key: String, val name: String, val logo: String?, val record: String?)
    private val paths = mapOf("nfl" to "football/nfl", "nba" to "basketball/nba", "nhl" to "hockey/nhl", "mlb" to "baseball/mlb", "ncaa" to "football/college-football")
    /** College teams are looked up by ESPN's numeric id. */
    private val collegeIds = mapOf("wis" to "275", "mich" to "130", "osu" to "194", "colo" to "38", "ala" to "333", "uga" to "61", "tex" to "251", "nd" to "87")
    private val memory = HashMap<String, Team>()

    fun url(key: String): String? {
        val lg = key.substringBefore('.'); val abbr = key.substringAfter('.')
        val p = paths[lg] ?: return null
        val id = if (lg == "ncaa") collegeIds[abbr] ?: return null else abbr
        return "https://site.api.espn.com/apis/site/v2/sports/$p/teams/$id"
    }

    fun parse(key: String, body: String): Team? {
        val t = Json.parseObj(body)?.get("team") as? Map<*, *> ?: return null
        // 1.31 review S4: through ESPN's resizer (some team logos are 4096 px, past the image loader's 8 MP rule).
        val logo = me.proctor.shieldplayer.game.EspnScores.logo((t["logos"] as? List<*>)?.filterIsInstance<Map<*, *>>()?.firstOrNull()?.let { Json.s(it, "href") })
        val record = ((t["record"] as? Map<*, *>)?.get("items") as? List<*>)?.filterIsInstance<Map<*, *>>()?.firstOrNull()?.let { Json.s(it, "summary") }
        return Team(key, Json.s(t, "displayName") ?: key, logo, record)
    }

    fun team(ctx: Context, key: String): Team? {
        if (!me.proctor.shieldplayer.preview.NetGate.allowed("team-art")) return null
        // The key comes from synced data: only a known team ever names a cache file or a request.
        if (key !in me.proctor.shieldplayer.sync.Teams.ALL || !key.matches(Regex("[a-z]+\\.[a-z0-9]+"))) return null
        synchronized(memory) { memory[key]?.let { return it } }
        val f = File(File(ctx.cacheDir, "espn").apply { mkdirs() }, "$key.json")
        val body = if (f.isFile && System.currentTimeMillis() - f.lastModified() < 12 * 3_600_000L) f.readText() else {
            val u = url(key) ?: return null
            val c = URL(u).openConnection() as HttpURLConnection
            try {
                c.connectTimeout = 6_000; c.readTimeout = 10_000; AppAgent.on(c)
                if (c.responseCode == 200) c.inputStream.use { Tmdb.body(it) }?.also { runCatching { f.writeText(it) } } else { c.discardBody(); null } // capped (M8)
            } catch (e: Exception) { null } finally { c.disconnect() } ?: f.takeIf { it.isFile }?.readText()
        } ?: return null
        return parse(key, body)?.also { synchronized(memory) { memory[key] = it } }
    }
}
