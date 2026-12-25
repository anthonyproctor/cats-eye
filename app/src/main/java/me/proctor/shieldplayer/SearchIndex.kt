package me.proctor.shieldplayer

import java.text.Normalizer

/**
 * Search over the whole catalog, built once after it loads (off the main thread). Names are stored folded
 * (lowercase, accents removed, punctuation to spaces, with a leading space so "starts a word" is one check).
 * A query scans plain arrays: no allocation per item, no list-membership checks, so 14,000 titles take a few ms.
 */
class SearchIndex(private val channels: List<Channel>, private val movies: List<Movie>, private val shows: List<Show>) {
    private val chN = Array(channels.size) { norm(channels[it].name) }
    private val mvN = Array(movies.size) { norm(movies[it].title) }
    private val shN = Array(shows.size) { norm(shows[it].title) }

    data class Result(val channels: List<Channel>, val movies: List<Movie>, val shows: List<Show>) {
        val total get() = channels.size + movies.size + shows.size
    }

    /** Ranked: name starts with the query, then a word starts with it, then it appears anywhere. [cap] per kind. */
    fun search(query: String, cap: Int = CAP): Result {
        val q = norm(query).trim()
        if (q.isEmpty()) return Result(emptyList(), emptyList(), emptyList())
        return Result(rank(channels, chN, q, cap), rank(movies, mvN, q, cap), rank(shows, shN, q, cap))
    }

    /** 1.45: channels only (Bring your favorites on the TV). */
    fun channels(query: String, cap: Int = CAP): List<Channel> = norm(query).trim().let { q -> if (q.isEmpty()) emptyList() else rank(channels, chN, q, cap) }

    /** 1.46: movies and shows only, best matches of both first (Bring your favorites on the TV). */
    fun titles(query: String, cap: Int = CAP): Pair<List<Movie>, List<Show>> = norm(query).trim().let { q -> if (q.isEmpty()) emptyList<Movie>() to emptyList() else rank(movies, mvN, q, cap) to rank(shows, shN, q, cap) }

    private fun <T> rank(items: List<T>, names: Array<String>, q: String, cap: Int): List<T> {
        val starts = ArrayList<T>(); val words = ArrayList<T>(); val anywhere = ArrayList<T>()
        val word = " $q"
        for (i in names.indices) {
            val n = names[i]
            when {
                n.startsWith(word) -> if (starts.size < cap) starts += items[i]
                n.contains(word) -> if (words.size < cap) words += items[i]
                n.contains(q) -> if (anywhere.size < cap) anywhere += items[i]
            }
        }
        return (starts + words + anywhere).take(cap)
    }

    companion object {
        const val CAP = 40
        private val marks = Regex("\\p{M}+")
        private val nonWord = Regex("[^a-z0-9]+")

        fun norm(s: String): String =
            " " + nonWord.replace(marks.replace(Normalizer.normalize(s.lowercase(), Normalizer.Form.NFD), ""), " ").trim()
    }
}

/** Debug-only timing for the search keyboard: key press to echo, and key press to results. Logs numbers only. */
object SearchPerf {
    @Volatile var keyAt = 0L
    @Volatile var legacy = false // debug switch: the old synchronous search, for before/after numbers
    val echo = ArrayList<Long>()
    val results = ArrayList<Long>()

    fun key() { keyAt = android.os.SystemClock.uptimeMillis() }

    fun echoed() {
        if (!BuildConfig.DEBUG || keyAt == 0L) return
        val ms = android.os.SystemClock.uptimeMillis() - keyAt
        synchronized(echo) { echo += ms }
        android.util.Log.i("ShieldPlayer", "searchperf echo_ms=$ms legacy=$legacy")
    }

    fun resultsShown() {
        if (!BuildConfig.DEBUG || keyAt == 0L) return
        val ms = android.os.SystemClock.uptimeMillis() - keyAt
        synchronized(results) { results += ms }
        android.util.Log.i("ShieldPlayer", "searchperf results_ms=$ms legacy=$legacy")
    }
}
