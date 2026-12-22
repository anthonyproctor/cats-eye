package me.proctor.shieldplayer.game

import me.proctor.shieldplayer.Channel
import me.proctor.shieldplayer.FeedNames
import me.proctor.shieldplayer.TeamMatch

/**
 * 1.42 (Kelsey and Anthony, 12/21: "a lot of the time we want to watch pregame"): OK on a game that starts soon asks
 * "Go to <channel> now" or "Set a reminder". Which channel that is, worked out here. Pure (PregameChannelTest).
 */
object PregameChannel {
    /** The choice is offered for a game starting within this long (its network's pregame show); further out OK is the reminder. */
    const val WITHIN_MS = 6 * 3600_000L

    /** Not started (ESPN may still say "pre" a while past the listed time), with a time, and close enough for a pregame show. */
    fun offered(p: LiveLink.Phase, startMs: Long, timeKnown: Boolean, nowMs: Long): Boolean =
        p == LiveLink.Phase.UPCOMING && timeKnown && startMs - nowMs <= WITHIN_MS

    /** A channel and what its guide lists at the start of the game (null: nothing listed). */
    data class Row(val channel: Channel, val titleAtStart: String?)

    private fun words(s: SideTeam) = listOf(s.short, s.name, s.name.substringAfterLast(' ')).filter { it.length >= 3 }.distinct()

    /** ESPN's short names for networks whose channels are listed under a longer one. */
    private val ALIAS = mapOf("fs1" to "foxsports1", "fs2" to "foxsports2", "usanet" to "usanetwork", "usa" to "usanetwork", "nflnet" to "nflnetwork", "nfln" to "nflnetwork",
        "mlbnet" to "mlbnetwork", "mlbn" to "mlbnetwork", "nhlnet" to "nhlnetwork", "nhln" to "nhlnetwork", "cbssn" to "cbssportsnetwork", "btn" to "bigtennetwork",
        "bigten" to "bigtennetwork", "secn" to "secnetwork", "accn" to "accnetwork")

    /** "US: ESPN 2 FHD", "ESPN2" and "FS1", "Fox Sports 1": the same name once tags, spaces and short forms are off. */
    private fun plain(n: String) = FeedNames.parse(n).display.lowercase().replace(Regex("[^a-z0-9+&]+"), "").let { ALIAS[it] ?: it }

    /** "ESPN/ABC" is both; "FOX" is itself. */
    fun networks(n: String?): List<String> = n.orEmpty().split('/', ',').map { plain(it) }.filter { it.isNotBlank() }.distinct()

    /** Another game by its title: "Bears at Lions", "Bears vs. Lions". */
    private val MATCHUP = Regex("(?i)\\s(at|vs\\.?|v|@)\\s")

    /** Games this close together can share a network's name while each city sees its own. */
    private const val SAME_TIME_MS = 90 * 60_000L

    /**
     * The channels that carry [f], best kind first: the guide names both teams at its start; else the channel is the
     * network ESPN names (a US one, by [us]), unless the guide has another game on it then or one of the league's
     * [others] (read only when it comes to that; null when they couldn't be) is on that network around the same time. Empty: nothing sure enough to offer.
     */
    fun find(f: Fixture, rows: List<Row>, others: () -> List<Fixture>? = { emptyList() }, us: (Channel) -> Boolean = { true }): List<Channel> {
        // A word both teams share ("Tigers") names neither.
        val shared = words(f.away).map { it.lowercase() }.intersect(words(f.home).map { it.lowercase() }.toSet())
        val a = words(f.away).filter { it.lowercase() !in shared }; val h = words(f.home).filter { it.lowercase() !in shared }
        val both = rows.filter { r -> r.titleAtStart?.let { TeamMatch.mentions(it, a) && TeamMatch.mentions(it, h) } == true }
        if (both.isNotEmpty()) return both.map { it.channel }
        val nets = networks(f.network).toSet()
        if (nets.isEmpty()) return emptyList()
        val league = others() ?: return emptyList()
        if (league.any { o -> o.id != f.id && kotlin.math.abs(o.startMs - f.startMs) < SAME_TIME_MS && networks(o.network).any { it in nets } }) return emptyList()
        return byNetwork(f.network, rows) { t -> TeamMatch.mentions(t, a) || TeamMatch.mentions(t, h) }.filter(us)
    }

    /** The channels named exactly as [network]; [ours] says whether a matchup title on one is this game's. */
    fun byNetwork(network: String?, rows: List<Row>, ours: (String) -> Boolean = { true }): List<Channel> {
        val nets = networks(network)
        if (nets.isEmpty()) return emptyList()
        return rows.filter { r -> plain(r.channel.name) in nets && r.titleAtStart.let { it == null || !MATCHUP.containsMatchIn(it) || ours(it) } }.map { it.channel }
    }
}
