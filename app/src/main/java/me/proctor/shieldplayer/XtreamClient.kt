package me.proctor.shieldplayer

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/** Blocking HTTP calls. Call from a background thread. Errors never include the request URL. */
class XtreamClient(private val creds: Credentials, private val connectMs: Int = 15_000, private val readMs: Int = 30_000) {
    companion object {
        /** A provider guide on a public host may not redirect into the home network (M6); one on the LAN still may. */
        const val XMLTV_NO_PUBLIC_TO_PRIVATE = true
    }

    private fun get(url: String): String {
        me.proctor.shieldplayer.preview.NetGate.check("xtream")
        val conn = try {
            URL(url).openConnection() as HttpURLConnection
        } catch (e: Exception) {
            throw XtreamException("That server address isn't valid.", e.javaClass.simpleName, ErrorKind.BAD_ADDRESS)
        }
        try {
            conn.connectTimeout = connectMs
            conn.readTimeout = readMs
            conn.instanceFollowRedirects = true
            conn.setRequestProperty("Accept", "application/json")
            val code = conn.responseCode
            if (code !in 200..299) Errors.fromApiHttp(code).let { k -> conn.discardBody(); throw XtreamException(Errors.friendly(k).title, "HTTP $code", k) }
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
        AccountCheck(true, true, a.maxConnections, a.activeConnections, a.counted)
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
     * Opens xmltv.php as a stream (gzip handled), with the guide download caps (threat-1.12 M2). Caller must close.
     * Returns null for an empty body; throws on an HTTP error or a cap, so a failure never replaces a good guide.
     */
    fun openXmltv(): java.io.Reader? = me.proctor.shieldplayer.guide.Fetch.open(Xtream.xmltvUrl(creds), noPublicToPrivate = XMLTV_NO_PUBLIC_TO_PRIVATE)

    /** Raw get_short_epg JSON, or null on any failure (the overlay then shows no guide line). */
    fun shortEpgJson(streamId: String): String? = try {
        get(Xtream.epgUrl(creds, streamId, 4))
    } catch (e: Exception) {
        null
    }
}
