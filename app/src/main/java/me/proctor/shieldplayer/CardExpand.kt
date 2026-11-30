package me.proctor.shieldplayer

/**
 * 1.16 expanded card (Prime-style): when a poster card keeps focus for [dwellMs] it grows into a bigger card with a
 * trailer or a panning backdrop. This gate decides when, and keeps scrolling smooth on the 2017 Shield:
 * - nothing expands while a D-pad key is held (key repeat), and not until [quietMs] after the last key;
 * - every focus change restarts the wait (debounce), so skimming along a row never expands anything.
 * Pure and unit tested (CardExpandTest). Times are any monotonic clock in ms.
 */
class ExpandGate(val dwellMs: Long = DWELL_MS, val quietMs: Long = QUIET_MS) {
    var focusKey: String? = null; private set
    private var focusAt = Long.MIN_VALUE / 2
    private var lastKeyAt = Long.MIN_VALUE / 2
    var held = false; private set

    /** A card took focus. The same card again (focus back from the expanded card's buttons) doesn't restart. */
    fun focus(key: String?, now: Long) {
        if (key == focusKey) return
        focusKey = key; focusAt = now; dismissed = null
    }

    /** Back closed the card (final-1.16.1 M1): it stays closed until focus moves to another card (or away and back). */
    private var dismissed: String? = null
    fun dismiss() { dismissed = focusKey }

    /** Every D-pad key: down with a repeat count > 0 means it's being held; up ends the hold. */
    fun key(down: Boolean, repeatCount: Int, now: Long) {
        lastKeyAt = now
        held = down && repeatCount > 0
        if (!down) held = false
    }

    fun ready(now: Long): Boolean = focusKey != null && focusKey != dismissed && !held && now - focusAt >= dwellMs && now - lastKeyAt >= quietMs

    /** How long to wait before asking again (at least a frame or two, at most the remaining dwell). */
    fun waitMs(now: Long): Long {
        if (held || (focusKey != null && focusKey == dismissed)) return 120
        val dwell = dwellMs - (now - focusAt)
        val quiet = quietMs - (now - lastKeyAt)
        return maxOf(dwell, quiet, 32L)
    }

    companion object {
        const val DWELL_MS = 1_500L
        const val QUIET_MS = 350L
    }
}

/**
 * Exactly one instance of an expensive view (the trailer WebView), reused and never one per card. [obtain] hands
 * back the live one or makes it; [release] destroys it (pause, background, player start, leaving the screen).
 * Pure, so the "never more than one" rule has a test.
 */
class SingleSlot<V : Any>(private val dispose: (V) -> Unit) {
    private var v: V? = null
    var created = 0; private set
    fun obtain(create: () -> V): V = v ?: create().also { v = it; created++ }
    fun current(): V? = v
    val live: Int get() = if (v == null) 0 else 1
    fun release() { val old = v ?: return; v = null; dispose(old) }
}

/** What the expanded card shows under the trailer. Pure, unit tested. */
object CardInfo {
    /** "Resume S3 E1" (a show with progress), "Resume 42 min" (a movie with progress), else "Play". */
    fun primaryLabel(tile: Tile, resume: ResumePoint?): String = when (tile) {
        is Tile.Film -> resume?.takeIf { it.positionMs > 0 }?.let { "Resume ${minutes(it.positionMs)}" } ?: "Play"
        is Tile.Series -> resume?.label?.let { episodeLabel(it) }?.let { "Resume $it" } ?: "Play"
        is Tile.Live -> "Watch"
    }

    /** "S3:E1" (how resume labels are stored) reads "S3 E1" on the button. */
    fun episodeLabel(label: String): String? {
        val m = Regex("""S(\d{1,3})\s*:?\s*E(\d{1,4})""", RegexOption.IGNORE_CASE).find(label) ?: return null
        return "S${m.groupValues[1].toInt()} E${m.groupValues[2].toInt()}"
    }

    fun minutes(ms: Long): String {
        val m = (ms / 60_000).coerceAtLeast(1)
        return if (m >= 60) "${m / 60} h ${m % 60} min" else "$m min"
    }

    /** Badges in order: star rating, year, seasons, "New episode", content rating. Blank ones are skipped. */
    fun badges(stars: Double?, year: Int?, seasons: Int?, newEpisodes: Int?, contentRating: String?): List<String> = listOfNotNull(
        stars?.takeIf { it > 0 }?.let { "★ %.1f".format(java.util.Locale.US, it) },
        year?.toString(),
        seasons?.takeIf { it > 0 }?.let { if (it == 1) "1 season" else "$it seasons" },
        newEpisodes?.takeIf { it > 0 }?.let { if (it == 1) "New episode" else "$it new episodes" },
        contentRating?.trim()?.takeIf { it.isNotEmpty() && it.length <= 12 },
    )
}
