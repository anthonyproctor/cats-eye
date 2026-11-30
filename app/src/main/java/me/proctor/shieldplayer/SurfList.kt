package me.proctor.shieldplayer

/**
 * Living room review #7 (1.17): tuned from Favorites, channel up and down was locked to "Favorite Channels 1 of 1".
 * Surf within the list you came from; when that list has only one channel, surf the full lineup instead
 * ("All channels", in channel-number order), starting on the same channel. The banner names the list briefly.
 */
object SurfList {
    const val ALL = "All channels"

    data class Surf(val title: String, val channels: List<Channel>, val index: Int)

    /** The banner's list name: "Favorite Channels" reads "Favorites". */
    fun bannerTitle(title: String): String = when (title) { "Favorite Channels" -> "Favorites"; else -> title }

    /** The full lineup to fall back to: every visible channel once, by number (unnumbered ones last, by name). */
    fun lineup(groups: List<CategoryGroup>): List<Channel> {
        val seen = HashSet<String>()
        val out = ArrayList<Channel>()
        for (g in groups) for (c in g.channels) if (seen.add(c.streamId)) out += c
        return out.sortedWith(compareBy<Channel>({ it.number == null }, { it.number ?: 0 }, { it.name.lowercase() }))
    }

    fun resolve(title: String, channels: List<Channel>, index: Int, lineup: () -> List<Channel>): Surf {
        val i = index.coerceIn(0, (channels.size - 1).coerceAtLeast(0))
        if (channels.size > 1) return Surf(bannerTitle(title), channels, i)
        val ch = channels.getOrNull(i) ?: return Surf(bannerTitle(title), channels, i)
        val all = lineup()
        val at = all.indexOfFirst { it.streamId == ch.streamId }
        if (all.size < 2 || at < 0) return Surf(bannerTitle(title), channels, i)
        return Surf(ALL, all, at)
    }
}
