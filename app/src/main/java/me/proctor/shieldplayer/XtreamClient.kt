package me.proctor.shieldplayer

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/** Blocking HTTP calls. Call from a background thread. Errors never include the request URL. */
class XtreamClient(private val creds: Credentials) {

    private fun get(url: String): String {
        val conn = try {
            URL(url).openConnection() as HttpURLConnection
        } catch (e: Exception) {
            throw XtreamException("That server address isn't valid.", e.javaClass.simpleName, ErrorKind.BAD_ADDRESS)
        }
        try {
            conn.connectTimeout = 15_000
            conn.readTimeout = 30_000
            conn.instanceFollowRedirects = true
            conn.setRequestProperty("Accept", "application/json")
            val code = conn.responseCode
            if (code !in 200..299) Errors.fromApiHttp(code).let { k -> throw XtreamException(Errors.friendly(k).title, "HTTP $code", k) }
            return conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        } catch (e: XtreamException) {
            throw e
        } catch (e: IOException) {
            throw XtreamException(Errors.friendly(ErrorKind.UNREACHABLE).title, e.javaClass.simpleName, ErrorKind.UNREACHABLE)
        } finally {
            conn.disconnect()
        }
    }

    fun login(): AccountInfo = Xtream.checkAuth(get(Xtream.apiUrl(creds)))

    /** Fresh account state after a playback refusal; null if the check itself failed. */
    fun accountCheck(): AccountCheck? = try {
        val a = login()
        AccountCheck(true, true, a.maxConnections, a.activeConnections)
    } catch (e: XtreamException) {
        when (e.kind) {
            ErrorKind.BAD_LOGIN -> AccountCheck(false, true, 1, 0)
            ErrorKind.ACCOUNT_INACTIVE -> AccountCheck(true, false, 1, 0)
            else -> null
        }
    }

    fun loadGroups(): List<CategoryGroup> {
        val cats = Xtream.parseCategories(get(Xtream.apiUrl(creds, "get_live_categories")))
        val streams = Xtream.parseStreams(get(Xtream.apiUrl(creds, "get_live_streams")))
        return Xtream.group(cats, streams)
    }

    fun loadMovies(): Pair<List<Category>, List<Movie>> =
        Xtream.parseCategories(get(Xtream.apiUrl(creds, "get_vod_categories"))) to Vod.parseMovies(get(Xtream.apiUrl(creds, "get_vod_streams")))

    fun loadShows(): Pair<List<Category>, List<Show>> =
        Xtream.parseCategories(get(Xtream.apiUrl(creds, "get_series_categories"))) to Vod.parseShows(get(Xtream.apiUrl(creds, "get_series")))

    fun seriesInfo(seriesId: String): SeriesInfo =
        Vod.parseSeriesInfo(get(Xtream.apiUrl(creds, "get_series_info") + "&series_id=" + java.net.URLEncoder.encode(seriesId, "UTF-8")))

    fun movieInfo(movieId: String): MovieInfo =
        Vod.parseMovieInfo(get(Xtream.apiUrl(creds, "get_vod_info") + "&vod_id=" + java.net.URLEncoder.encode(movieId, "UTF-8")))

    /**
     * Opens xmltv.php as a stream (gzip handled). Caller must close. Returns null for an empty body,
     * which this provider sends when it has no guide.
     */
    fun openXmltv(): java.io.Reader? {
        val conn = try { URL(Xtream.xmltvUrl(creds)).openConnection() as HttpURLConnection } catch (e: Exception) { return null }
        conn.connectTimeout = 15_000
        conn.readTimeout = 60_000
        val code = try { conn.responseCode } catch (e: IOException) { conn.disconnect(); return null }
        if (code !in 200..299) { conn.disconnect(); return null }
        val raw = java.io.BufferedInputStream(conn.inputStream, 64 * 1024)
        raw.mark(4)
        val b0 = raw.read(); val b1 = raw.read()
        raw.reset()
        if (b0 < 0) { raw.close(); conn.disconnect(); return null }
        val stream = if (b0 == 0x1f && b1 == 0x8b) java.util.zip.GZIPInputStream(raw, 64 * 1024) else raw
        return object : java.io.InputStreamReader(stream, Charsets.UTF_8) {
            override fun close() { try { super.close() } finally { conn.disconnect() } }
        }
    }

    /** Raw get_short_epg JSON, or null on any failure (the overlay then shows no guide line). */
    fun shortEpgJson(streamId: String): String? = try {
        get(Xtream.epgUrl(creds, streamId, 4))
    } catch (e: Exception) {
        null
    }
}
