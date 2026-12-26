package me.proctor.shieldplayer

import java.text.Normalizer

/**
 * Search over the whole catalog, built once after it loads (off the main thread). Names are stored folded
 * (lowercase, accents removed, punctuation to spaces, with a leading space so "starts a word" is one check).
 * A query scans plain arrays: no allocation per item, no list-membership checks, so 14,000 titles take a few ms.
 */
class SearchIndex(private val channels: List<Channel>, private val movies: List<Movie>, private val shows: List<Show>) {
    private val chN = Array(channels.size) { norm(channels[it].name) }
    /** 1.47: each channel's bare name ([key]), and the same without a tag in front ("US: CNN HD"), where it has one. */
    private val chKey = Array(channels.size) { key(channels[it].name) }
    private val chBare = Array(channels.size) { i -> TAG.find(channels[i].name)?.let { key(channels[i].name.substring(it.range.last + 1)) } }
    private val mvN = Array(movies.size) { norm(movies[it].title) }
    private val shN = Array(shows.size) { norm(shows[it].title) }

    data class Result(val channels: List<Channel>, val movies: List<Movie>, val shows: List<Show>) {
        val total get() = channels.size + movies.size + shows.size
    }

    /**
     * Ranked: the title itself, then titles that start with the query, then a word that does, then anywhere. [cap] per kind.
     * Channels have their own order ([rankChannels]); [favorite] says which are the viewer's.
     */
    fun search(query: String, cap: Int = CAP, favorite: (Channel) -> Boolean = { false }): Result {
        val q = norm(query).trim()
        if (q.isEmpty()) return Result(emptyList(), emptyList(), emptyList())
        return Result(rankChannels(query, q, cap, favorite), rank(movies, mvN, q, cap), rank(shows, shN, q, cap))
    }

    /** 1.45: channels only (Bring your favorites on the TV). */
    fun channels(query: String, cap: Int = CAP): List<Channel> = norm(query).trim().let { q -> if (q.isEmpty()) emptyList() else rankChannels(query, q, cap) { false } }

    /** 1.46: movies and shows only, best matches of both first (Bring your favorites on the TV). */
    fun titles(query: String, cap: Int = CAP): Pair<List<Movie>, List<Show>> = norm(query).trim().let { q -> if (q.isEmpty()) emptyList<Movie>() to emptyList() else rank(movies, mvN, q, cap) to rank(shows, shN, q, cap) }

    /**
     * 1.47 (on a real box "cnn" showed CNN International and CNN (UK) but no plain CNN, and "espn 2" showed ESPN+ 23): the
     * channel itself, however it's written; the viewer's favorites that match; the channel with a tag in front; names that
     * start with the query as whole words; then the rest in the old order. Every channel is ranked before the cap, and
     * those with a logo come first only inside their own group (across all of them, it sent a plain CNN without one to the end).
     */
    private fun rankChannels(query: String, q: String, cap: Int, favorite: (Channel) -> Boolean): List<Channel> {
        val k = key(query); val word = " $q"
        val g = Array(7) { ArrayList<Channel>() }
        for (i in channels.indices) {
            val n = chN[i]
            val c = channels[i]
            val at = when {
                chKey[i] == k -> 0
                n.startsWith(word) -> if (n.length == word.length || n[word.length] == ' ') 3 else 4
                chBare[i] == k -> 2
                n.contains(word) -> 5
                n.contains(q) -> 6
                else -> continue
            }
            val to = if (at != 0 && favorite(c)) 1 else at
            if (g[to].size < cap) g[to] += c
        }
        fun logos(l: List<Channel>) = l.sortedBy { it.logo.isNullOrBlank() }
        return (logos(g[0]) + logos(g[1]) + logos(g[2]) + logos(g[3]) + logos((g[4] + g[5] + g[6]).take(cap))).take(cap)
    }

    private fun <T> rank(items: List<T>, names: Array<String>, q: String, cap: Int): List<T> {
        val exact = ArrayList<T>(); val starts = ArrayList<T>(); val words = ArrayList<T>(); val anywhere = ArrayList<T>()
        val word = " $q"
        for (i in names.indices) {
            val n = names[i]
            when {
                n == word -> if (exact.size < cap) exact += items[i]
                n.startsWith(word) -> if (starts.size < cap) starts += items[i]
                n.contains(word) -> if (words.size < cap) words += items[i]
                n.contains(q) -> if (anywhere.size < cap) anywhere += items[i]
            }
        }
        return (exact + starts + words + anywhere).take(cap)
    }

    companion object {
        const val CAP = 40
        private val marks = Regex("\\p{M}+")
        private val nonWord = Regex("[^a-z0-9]+")

        /** "US: ", "UK| ": a short tag some services put in front of a channel's name. */
        private val TAG = Regex("^\\s*[A-Za-z]{2,3}\\s*[:|]\\s*(?=\\S)")
        private val QUALITY = setOf("hd", "fhd", "uhd", "4k")

        /**
         * A channel's name for "is this the one that was typed": no case, accents, spaces, punctuation or picture quality at
         * the end, so "espn 2" is "ESPN2 HD". A plus is part of the name: ESPN+ 2 isn't ESPN 2.
         */
        fun key(s: String): String {
            val w = norm(s.replace("+", " plus ")).trim().split(' ')
            return w.dropLastWhile { it in QUALITY }.ifEmpty { w }.joinToString("")
        }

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
