package me.proctor.shieldplayer.subs

import me.proctor.shieldplayer.MiniJson
import java.net.URLEncoder
import java.util.Locale

/** What we know about a title when looking for subtitles. */
data class SubQuery(
    val language: String,              // ISO 639-1, e.g. "en"
    val tmdbId: String? = null,        // movie, or the show for an episode
    val imdbId: String? = null,        // digits only
    val title: String? = null,
    val year: Int? = null,
    val season: Int? = null,           // set for episodes
    val episode: Int? = null,
    val movieHash: String? = null,     // 16 hex digits, see OsHash
)

/** One search result, flattened to what ranking and the picker need. */
data class SubResult(
    val fileId: Long,
    val language: String,
    val release: String,
    val downloads: Int,
    val trusted: Boolean,
    val hashMatch: Boolean,
    val machine: Boolean,       // AI or machine translated
    val forcedOnly: Boolean,    // "foreign parts only"
    val hearingImpaired: Boolean,
)

/** The OpenSubtitles REST API (api.opensubtitles.com/api/v1): request building and response parsing. No I/O here. */
object OpenSubtitles {
    const val BASE = "https://api.opensubtitles.com/api/v1"
    const val USER_AGENT = "CatsEye v1.6"
    const val DAILY_LIMIT = 100

    /** imdb ids go to the API as bare digits: "tt0063350" -> "63350". */
    fun imdbDigits(raw: String?): String? = raw?.trim()?.removePrefix("tt")?.trimStart('0')?.takeIf { it.isNotEmpty() && it.all(Char::isDigit) }

    fun tmdbDigits(raw: String?): String? = raw?.trim()?.takeIf { it.isNotEmpty() && it.all(Char::isDigit) && it != "0" }

    /**
     * Query parameters, sorted and lowercase as the API asks (unsorted queries get redirected). Ids win over
     * title search. Episodes search by the parent show plus season and episode.
     */
    fun searchParams(q: SubQuery): List<Pair<String, String>> {
        val p = ArrayList<Pair<String, String>>()
        p += "languages" to q.language.lowercase(Locale.ROOT)
        val episode = q.season != null && q.episode != null
        val tmdb = tmdbDigits(q.tmdbId)
        val imdb = imdbDigits(q.imdbId)
        if (episode) {
            p += "type" to "episode"
            p += "season_number" to q.season.toString()
            p += "episode_number" to q.episode.toString()
            when {
                tmdb != null -> p += "parent_tmdb_id" to tmdb
                imdb != null -> p += "parent_imdb_id" to imdb
                q.title != null -> p += "query" to q.title.lowercase(Locale.ROOT)
            }
        } else {
            p += "type" to "movie"
            when {
                tmdb != null -> p += "tmdb_id" to tmdb
                imdb != null -> p += "imdb_id" to imdb
                q.title != null -> { p += "query" to q.title.lowercase(Locale.ROOT); q.year?.let { p += "year" to it.toString() } }
            }
        }
        q.movieHash?.let { p += "moviehash" to it.lowercase(Locale.ROOT) }
        return p.sortedBy { it.first }
    }

    fun searchUrl(q: SubQuery, base: String = BASE): String =
        "$base/subtitles?" + searchParams(q).joinToString("&") { (k, v) -> k + "=" + URLEncoder.encode(v, "UTF-8") }

    private fun bool(v: Any?) = v == true || v == "true" || v == 1L || v == 1
    private fun int(v: Any?) = when (v) { is Number -> v.toInt(); is String -> v.toIntOrNull() ?: 0; else -> 0 }
    private fun str(v: Any?) = when (v) { null -> null; is String -> v; is Number -> if (v.toDouble() % 1.0 == 0.0) v.toLong().toString() else v.toString(); else -> v.toString() }

    /**
     * Parses /subtitles. When [expectTmdb] is set, results whose feature points at a different title are dropped
     * (the catalogue has mislabelled uploads).
     */
    fun parseSearch(json: String, expectTmdb: String? = null): List<SubResult> {
        val root = runCatching { MiniJson.parse(json) as? Map<*, *> }.getOrNull() ?: return emptyList()
        val data = root["data"] as? List<*> ?: return emptyList()
        return data.mapNotNull { d ->
            val a = (d as? Map<*, *>)?.get("attributes") as? Map<*, *> ?: return@mapNotNull null
            val file = (a["files"] as? List<*>)?.firstOrNull() as? Map<*, *> ?: return@mapNotNull null
            val fileId = str(file["file_id"])?.toLongOrNull() ?: return@mapNotNull null
            val feature = a["feature_details"] as? Map<*, *>
            val featTmdb = str(feature?.get("tmdb_id")) ?: str(feature?.get("parent_tmdb_id"))
            if (expectTmdb != null && featTmdb != null && featTmdb != expectTmdb &&
                str(feature?.get("parent_tmdb_id")) != expectTmdb) return@mapNotNull null
            SubResult(
                fileId = fileId,
                language = str(a["language"]).orEmpty(),
                release = str(a["release"])?.trim().orEmpty().ifEmpty { str(file["file_name"]).orEmpty() },
                downloads = int(a["download_count"]),
                trusted = bool(a["from_trusted"]),
                hashMatch = bool(a["moviehash_match"]),
                machine = bool(a["ai_translated"]) || bool(a["machine_translated"]),
                forcedOnly = bool(a["foreign_parts_only"]),
                hearingImpaired = bool(a["hearing_impaired"]),
            )
        }.distinctBy { it.fileId }
    }

    /**
     * Best first: a file-hash match (same release, so in sync), then trusted uploaders, then most downloaded.
     * Machine translations and "foreign parts only" files go last unless forced subtitles are wanted.
     */
    fun rank(results: List<SubResult>, wantForced: Boolean = false): List<SubResult> = results.sortedWith(
        compareBy<SubResult> { it.machine }
            .thenBy { if (wantForced) !it.forcedOnly else it.forcedOnly }
            .thenByDescending { it.hashMatch }
            .thenByDescending { it.trusted }
            .thenByDescending { it.downloads }
            .thenBy { it.fileId },
    )

    data class DownloadInfo(val link: String?, val remaining: Int?, val resetUtc: String?, val message: String?)

    fun parseDownload(json: String): DownloadInfo {
        val m = runCatching { MiniJson.parse(json) as? Map<*, *> }.getOrNull() ?: return DownloadInfo(null, null, null, null)
        return DownloadInfo(str(m["link"]), (m["remaining"] as? Number)?.toInt(), str(m["reset_time_utc"]), str(m["message"]))
    }

    data class LoginInfo(val token: String?, val baseUrl: String?, val allowedDownloads: Int?)

    fun parseLogin(json: String): LoginInfo {
        val m = runCatching { MiniJson.parse(json) as? Map<*, *> }.getOrNull() ?: return LoginInfo(null, null, null)
        val user = m["user"] as? Map<*, *>
        // The login answer names a server to use; only an https OpenSubtitles host is accepted.
        val base = str(m["base_url"])?.trim()?.takeIf { it.isNotEmpty() }?.let { b ->
            b.removePrefix("https://").removePrefix("http://").substringBefore('/').lowercase()
                .takeIf { h -> h.matches(Regex("[a-z0-9.-]+")) && (h == "opensubtitles.com" || h.endsWith(".opensubtitles.com")) }
                ?.let { "https://$it/api/v1" }
        }
        return LoginInfo(str(m["token"]), base, (user?.get("allowed_downloads") as? Number)?.toInt())
    }

    fun jsonString(s: String) = "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n") + "\""
}

/**
 * The OpenSubtitles file hash: file size plus the 64-bit little-endian word sums of the first and last 64 KiB.
 * [head] and [tail] are those two chunks (shorter for small files).
 */
object OsHash {
    const val CHUNK = 65536

    fun compute(size: Long, head: ByteArray, tail: ByteArray): String {
        var h = size
        fun add(b: ByteArray) {
            var i = 0
            while (i + 8 <= b.size) {
                var w = 0L
                for (k in 7 downTo 0) w = (w shl 8) or (b[i + k].toLong() and 0xFF)
                h += w
                i += 8
            }
        }
        add(head); add(tail)
        return "%016x".format(h)
    }
}
