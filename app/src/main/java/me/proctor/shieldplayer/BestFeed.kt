package me.proctor.shieldplayer

import android.content.Context

/**
 * Best feed (1.15). Providers often carry one channel several times ("ESPN FHD", "ESPN HD", "ESPN 4K", "ESPN RAW",
 * backups). Duplicates are grouped by a normalized name, within one section only, and lists show one entry per group.
 * Quality is learned passively while watching (and by an explicit "Test feeds" run that plays each variant in turn
 * on the stream already open, never a second connection). The pure parts here are unit tested.
 */
object FeedNames {
    /** Quality and alternate tags, as whole words. Numbers alone are NOT tags: "ESPN 2" is its own channel. */
    internal val TAGS = setOf(
        "FHD", "UHD", "4K", "8K", "HD", "SD", "HQ", "LQ", "HEVC", "H265", "H264", "H.265", "H.264", "X265", "X264", "AVC",
        "RAW", "60FPS", "50FPS", "30FPS", "25FPS", "2160P", "1080P", "1080I", "720P", "576P", "576I", "480P", "HDR", "SDR",
        "BACKUP", "BKP", "ALT", "FHD+", "HD+",
    )
    /**
     * Tags that may carry an alternate number after them ("BACKUP 2", "ALT1"). Only these: 1.16.2 (review M2) found
     * that "FEED 1/2", "LINK 1", "#1/#2", "(1)/(2)" and "[01]/[02]" name different event channels on sports
     * sections ("NHL #1" and "NHL #2" are two games), so a number there is part of the name and never merges.
     */
    internal val NUMBERED = setOf("BACKUP", "BKP", "ALT")
    private val SUPERSCRIPT = mapOf(
        "ᴴᴰ" to " HD ", "ᶠᴴᴰ" to " FHD ", "ᵁᴴᴰ" to " UHD ", "ᴿᴬᵂ" to " RAW ", "ˢᴰ" to " SD ", "⁴ᴷ" to " 4K ", "ᴴᴱⱽᶜ" to " HEVC ",
        "⁶⁰ᶠᵖˢ" to " 60FPS ", "ᴮᴬᶜᴷᵁᴾ" to " BACKUP ",
    )
    /** Two or three letter country or region codes seen as "US:" or "UK |" prefixes, or a bare last word. */
    internal val COUNTRY = setOf(
        "US", "USA", "UK", "CA", "CAN", "AU", "NZ", "IE", "IN", "MX", "BR", "AR", "ES", "PT", "FR", "DE", "IT", "NL", "BE",
        "CH", "AT", "SE", "NO", "DK", "FI", "PL", "TR", "GR", "AR", "ZA", "LAT", "LATAM", "EU", "EN", "INT",
    )

    // Compiled once (garage 1.17 cold start): parse runs for every channel at start, and compiling these per call
    // was about half of a 4 s main-thread freeze on the 2017 Shield.
    private val BRACKET = Regex("[\\[({]([^\\])}]*)[\\])}]")
    private val SPLIT_PARTS = Regex("[\\s/|,]+")
    private val ALT_NUMBER = Regex("^#?\\d{1,2}$")
    private val COUNTRY_PREFIX = Regex("^\\s*([A-Za-z]{2,5})\\s*[:|]\\s*")
    private val SEPARATORS = Regex("[|_•★☆✦·*]+")
    private val DASHES = Regex("\\s[-–—:]+\\s|\\s[-–—:]+$|^[-–—:]+\\s")
    private val SPACES = Regex("\\s+")
    private val GLUED_ALT = Regex("^(BACKUP|BKP|ALT)#?\\d+$")
    private val NOT_BASE = Regex("[^\\p{L}\\p{N}+& ]")

    /** One channel name taken apart: the [base] that groups it, a [country] suffix if any, and its quality [tags]. */
    data class Parsed(val base: String, val country: String?, val tags: Set<String>, val display: String)

    fun parse(name: String): Parsed {
        var s = name
        SUPERSCRIPT.forEach { (k, v) -> s = s.replace(k, v) }
        // Bracketed parts that only hold tags, a country or an alternate number ("[FHD]", "(Backup 2)", "{US}") are
        // dropped and noted; any other bracket ("(East)", "(Pacific)") is part of the name and stays.
        val bracketed = ArrayList<String>()
        s = BRACKET.replace(s) { m ->
            val inner = m.groupValues[1].trim().uppercase()
            val parts = inner.split(SPLIT_PARTS).filter { it.isNotEmpty() }
            val numbers = parts.count { ALT_NUMBER.matches(it) }
            // A bracket of only numbers ("(1)", "[02]", "(#3)") numbers an event: it stays in the name (M2).
            if (parts.isNotEmpty() && numbers < parts.size && parts.all { it in TAGS || it in COUNTRY || it in NUMBERED || ALT_NUMBER.matches(it) }) { bracketed += inner; " " }
            else " " + m.groupValues[1] + " "
        }
        // A "US:" / "UK |" / "US -" country prefix.
        var country: String? = null
        COUNTRY_PREFIX.find(s)?.let { m ->
            val c = m.groupValues[1].uppercase()
            if (c in COUNTRY) { country = c; s = s.substring(m.range.last + 1) }
        }
        val words = s.replace(SEPARATORS, " ").replace(DASHES, " ")
            .trim().split(SPACES).filter { it.isNotEmpty() }.toMutableList()
        val tags = LinkedHashSet<String>()
        val display = ArrayList<String>()
        var i = 0
        while (i < words.size) {
            val w = words[i]; val u = w.uppercase().trimEnd(':', '-', ',')
            val glued = GLUED_ALT.matches(u)
            when {
                u in TAGS -> { tags += u; if (u in NUMBERED && words.getOrNull(i + 1)?.let { ALT_NUMBER.matches(it) } == true) i++ }
                u in NUMBERED && words.getOrNull(i + 1)?.let { ALT_NUMBER.matches(it) } == true -> { tags += u; i++ }
                glued -> tags += u.filter { it.isLetter() }.ifEmpty { "ALT" }
                else -> display += w
            }
            i++
        }
        bracketed.forEach { b ->
            b.split(SPLIT_PARTS).filter { it.isNotEmpty() }.forEach { p ->
                when { p in TAGS -> tags += p; p in COUNTRY && country == null -> country = p; p in NUMBERED || p.trimStart('#').all { it.isDigit() } -> tags += "ALT" }
            }
        }
        // A bare country word at the end ("ESPN US"): kept apart so "ESPN US" and "ESPN UK" never merge.
        if (display.size >= 2 && display.last().uppercase() in COUNTRY && country == null) { country = display.removeAt(display.lastIndex).uppercase() }
        val base = display.joinToString(" ") { it.uppercase() }.replace(NOT_BASE, "").replace(SPACES, " ").trim()
        return Parsed(base, country, tags, display.joinToString(" ").trim().ifEmpty { name.trim() })
    }

    /** Height a tag promises, for ordering feeds nothing has been measured on yet. */
    fun tagHeight(tags: Set<String>): Int = when {
        tags.any { it in setOf("4K", "UHD", "2160P", "8K") } -> 2160
        tags.any { it in setOf("FHD", "FHD+", "1080P", "1080I") } -> 1080
        tags.any { it in setOf("HD", "HD+", "720P") } -> 720
        tags.any { it in setOf("SD", "576P", "576I", "480P", "LQ") } -> 480
        else -> 0
    }
}

/** A set of feeds for one channel within one section. [members] are in the provider's order. */
data class FeedGroup(val key: String, val members: List<Channel>) {
    val size get() = members.size
}

object FeedGrouping {
    /** The group key for a channel: section, base name, and country when there is one. Null when the name is too thin. */
    fun key(categoryId: String, p: FeedNames.Parsed): String? =
        if (p.base.length < 2) null else "$categoryId|${p.base}" + (p.country?.let { "|$it" } ?: "")

    /**
     * Groups duplicates inside each section. Conservative: two names group only when their base names match
     * exactly after removing tags. A base with several countries keeps each country apart, and a bare name
     * beside country-tagged ones stays on its own (it could be any of them).
     */
    fun groups(channels: List<Channel>): List<FeedGroup> {
        val parsed = channels.map { it to FeedNames.parse(it.name) }
        val out = ArrayList<FeedGroup>()
        parsed.groupBy { (c, p) -> c.categoryId to p.base }.forEach { (cb, list) ->
            if (cb.second.length < 2 || list.size < 2) { list.forEach { (c, p) -> out += FeedGroup("${c.categoryId}|#${c.streamId}", listOf(c)) }; return@forEach }
            val countries = list.mapNotNull { it.second.country }.toSet()
            val byCountry = list.groupBy { (_, p) -> p.country }
            byCountry.forEach { (country, l) ->
                if (country == null && countries.isNotEmpty()) l.forEach { (c, _) -> out += FeedGroup("${c.categoryId}|#${c.streamId}", listOf(c)) }
                else out += FeedGroup(key(cb.first, l.first().second)!!, l.map { it.first })
            }
        }
        // Keep the provider's order: each group sits where its first member was.
        val pos = channels.withIndex().associate { it.value.streamId to it.index }
        return out.sortedBy { g -> g.members.minOf { pos.getValue(it.streamId) } }
    }

    /**
     * 1.16.2 (review M4): ids saved on any feed of a group (a favorite or a recent on "ESPN FHD" when the entry is
     * "ESPN HD") stand for the group's entry, in their first position, once. Ids with no group are unchanged.
     */
    fun toHeads(ids: List<String>, headOf: (String) -> String?): List<String> {
        val seen = LinkedHashSet<String>()
        ids.forEach { seen += headOf(it) ?: it }
        return seen.toList()
    }

    /** The feeds whose saved favorite should move to the group's entry: (member, head) for each non-head favorite. */
    fun moves(ids: List<String>, headOf: (String) -> String?): List<Pair<String, String>> =
        ids.mapNotNull { id -> headOf(id)?.takeIf { it != id }?.let { id to it } }

    /**
     * Collapses each section to one entry per group, and returns the groups that have more than one feed, by the
     * entry's stream id. The entry is the group's first member (a stable id for favorites and per-channel settings),
     * shown under the shared name with tags removed, and borrowing a guide id from a sibling if it has none.
     */
    fun collapse(sections: List<CategoryGroup>): Pair<List<CategoryGroup>, Map<String, FeedGroup>> {
        val multi = HashMap<String, FeedGroup>()
        val sections2 = sections.map { s ->
            val gs = groups(s.channels)
            if (gs.all { it.size == 1 }) return@map s
            s.copy(channels = gs.map { g ->
                val head = g.members.first()
                if (g.size == 1) head else {
                    multi[head.streamId] = g
                    head.copy(name = FeedNames.parse(head.name).display, epgId = head.epgId ?: g.members.firstNotNullOfOrNull { it.epgId })
                }
            })
        }
        return sections2 to multi
    }
}

/**
 * What one feed has shown while watched. Heights and rates are the last seen; [stalls] and [watchSec] decay by half
 * once [watchSec] passes [DECAY_AFTER_SEC], so an old bad night doesn't follow a feed forever.
 */
data class FeedRecord(
    val height: Int = 0, val fps: Float = 0f, val codec: String = "", val bps: Long = 0,
    val stalls: Int = 0, val watchSec: Int = 0, val seen: Long = 0,
) {
    val measured get() = height > 0
    val badge: String? get() = qualityBadge(height)

    fun encode(): String = listOf(height, fps, codec.filter { it.isLetterOrDigit() || it == '.' }.take(16), bps, stalls, watchSec, seen).joinToString(",")

    companion object {
        const val DECAY_AFTER_SEC = 4 * 3600

        fun decode(s: String?): FeedRecord? = runCatching {
            val p = s!!.split(',')
            if (p.size != 7) return null
            FeedRecord(p[0].toInt(), p[1].toFloat(), p[2], p[3].toLong(), p[4].toInt(), p[5].toInt(), p[6].toLong())
        }.getOrNull()

        fun qualityBadge(height: Int): String? = when {
            height <= 0 -> null
            height >= 2000 -> "4K"
            height >= 1000 -> "FHD"
            height >= 700 -> "HD"
            else -> "SD"
        }
    }

    /** Folds in one watch: the newest picture numbers win, stalls and time add up (with decay). */
    fun plus(height: Int, fps: Float, codec: String?, bps: Long, stalls: Int, watchSec: Int, now: Long): FeedRecord {
        var st = this.stalls + stalls; var ws = this.watchSec + watchSec
        if (ws > DECAY_AFTER_SEC) { st /= 2; ws /= 2 }
        return FeedRecord(
            height = if (height > 0) height else this.height, fps = if (fps > 0) fps else this.fps,
            codec = codec ?: this.codec, bps = if (bps > 0) bps else this.bps, stalls = st, watchSec = ws, seen = now,
        )
    }
}

/**
 * 1.23 (Anthony: "prefer US channels for US sports"): a US feed for a US-league game. On his 60 Hz TV with Match frame
 * rate off, a 50 fps UK or European feed judders, and a 59.94 to 50 Hz switch caused the 11/30 black blip. US means a
 * US/USA country tag, a known US network, or a US section (a US country prefix, a US league's own section, ESPN+). Never
 * guessed from city names. Pure (UsFeedsTest).
 */
object UsFeeds {
    private val US_COUNTRY = setOf("US", "USA")
    /** Networks and their sports channels, whole words, after FeedNames.parse took the tags off. */
    private val NETWORKS = Regex("(?i)\\b(espn\\s?(2|u|news|plus|\\+)?|abc|cbs( sports( network| hq)?)?|fox( sports( 1| 2)?)?|fs1|fs2|nbc( sports\\b.*)?|" +
        "nfl network|nfl red ?zone|red ?zone|nba tv|nhl network|mlb network|mlb tv|peacock|prime video|amazon prime|tnt( sports)?|tbs|tru ?tv|" +
        "big ten network|btn|sec network|acc network|longhorn network|pac-?12 network|cbs sports network|golf channel|" +
        "usa net(work)?|at&t sportsnet|spectrum sportsnet|bally sports|fanduel sports|marquee|yes network|nesn|msg|sny|root sports|altitude)\\b")
    /** Sports channels of other countries that share a US network's name ("SKY TNT SPORTS 1", Canada's Sportsnet and TSN). */
    private val ABROAD = Regex("(?i)^(sky|bt|tsn|dazn|bein|optus|kayo|supersport|astro|premier sports|eurosport)\\b|\\btsn\\s?\\d|^sportsnet\\b")
    /** A section a provider files US channels under: "US| SPORTS", "USA", a US league's section, ESPN+. */
    private val US_SECTION = Regex("(?i)^\\s*(us|usa)\\s*([:|\\-]|\\b)|^\\s*(nfl|nba|nhl|mlb|ncaaf?|espn\\s?\\+)\\b")

    fun isUs(name: String, section: String?): Boolean {
        val p = FeedNames.parse(name)
        p.country?.let { return it in US_COUNTRY }
        if (ABROAD.containsMatchIn(name.trim())) return false
        if (NETWORKS.containsMatchIn(p.display)) return true
        return section != null && US_SECTION.containsMatchIn(section.take(80))
    }
}

object FeedRanking {
    /**
     * Best first. Measured feeds that never stalled lead, best picture (lines), then the highest bitrate. Feeds not
     * measured yet come next in the provider's order (a tag like "FHD" only orders them among themselves); feeds
     * that stalled come last, fewest stalls per hour first.
     * 1.23: with [usFirst] (a US-league game, the setting on), healthy US feeds lead, then healthy others, then every
     * feed that stalled; inside each the order above stands.
     */
    fun rank(members: List<Channel>, records: (String) -> FeedRecord?): List<Channel> = rankUs(members, records, null)

    fun rankUs(members: List<Channel>, records: (String) -> FeedRecord?, usFirst: ((Channel) -> Boolean)?): List<Channel> {
        val idx = members.withIndex().associate { it.value.streamId to it.index }
        fun tier(r: FeedRecord?) = when { r == null || !r.measured && r.stalls == 0 -> 1; r.stalls == 0 -> 0; else -> 2 }
        fun group(c: Channel) = if (usFirst == null) 0 else if (tier(records(c.streamId)) == 2) 2 else if (usFirst(c)) 0 else 1
        return members.sortedWith(compareBy<Channel> { group(it) }.thenBy { tier(records(it.streamId)) }
            .thenBy { val r = records(it.streamId); if (r != null && r.stalls > 0) r.stalls * 3600.0 / maxOf(r.watchSec, 60) else 0.0 }
            .thenByDescending { records(it.streamId)?.height?.takeIf { h -> h > 0 } ?: 0 }
            .thenByDescending { records(it.streamId)?.bps ?: 0L }
            .thenBy { idx.getValue(it.streamId) })
    }

    /** The feed to play: the viewer's pick when it's still in the group, else the best ranked. */
    fun choose(group: FeedGroup, pick: String?, records: (String) -> FeedRecord?): Channel = chooseUs(group, pick, records, null)

    /** 1.23: [choose] with the US preference ([usFirst] null: today's order). His pick still wins. */
    fun chooseUs(group: FeedGroup, pick: String?, records: (String) -> FeedRecord?, usFirst: ((Channel) -> Boolean)?): Channel =
        group.members.firstOrNull { it.streamId == pick } ?: rankUs(group.members, records, usFirst).first()
}

/**
 * Per-feed records and per-group picks, bounded: at most [maxRecords] feeds and [maxPicks] groups, the least
 * recently seen evicted first. Pure (the Android store below persists it key by key).
 */
class FeedBook(val maxRecords: Int = MAX_RECORDS, val maxPicks: Int = MAX_PICKS) {
    private val records = LinkedHashMap<String, FeedRecord>(16, 0.75f, true)
    private val picks = LinkedHashMap<String, String>(16, 0.75f, true)

    val recordCount get() = records.size
    val pickCount get() = picks.size

    fun record(id: String): FeedRecord? = records[id]
    fun pick(group: String): String? = picks[group]

    /** Stores [r]; returns the ids evicted to stay in bounds. */
    fun put(id: String, r: FeedRecord): List<String> {
        records[id] = r
        val gone = ArrayList<String>()
        while (records.size > maxRecords) { val k = records.keys.first(); records.remove(k); gone += k }
        return gone
    }

    fun setPick(group: String, id: String?): List<String> {
        if (id == null) { picks.remove(group); return emptyList() }
        picks[group] = id
        val gone = ArrayList<String>()
        while (picks.size > maxPicks) { val k = picks.keys.first(); picks.remove(k); gone += k }
        return gone
    }

    /** Loads without disturbing the recency order more than it must: oldest seen first. */
    fun load(recs: Map<String, FeedRecord>, pk: Map<String, String>) {
        recs.entries.sortedBy { it.value.seen }.forEach { put(it.key, it.value) }
        pk.forEach { (g, id) -> setPick(g, id) }
    }

    companion object {
        const val MAX_RECORDS = 400
        const val MAX_PICKS = 200
        /** A key is a stream id (digits) or a group key; anything longer than this is refused, which bounds bytes. */
        const val MAX_KEY = 120
    }
}

/**
 * Persists a [FeedBook] per account in app-private storage, one preference per feed, so a change writes only that
 * key (and the ones evicted). Written only when a record actually changes, on the caller's background thread.
 */
class FeedStore(ctx: Context, account: String) {
    private val prefs = ctx.getSharedPreferences("feeds_" + Integer.toHexString(account.hashCode()), Context.MODE_PRIVATE)
    val book = FeedBook()

    init {
        val recs = HashMap<String, FeedRecord>(); val pk = HashMap<String, String>()
        prefs.all.forEach { (k, v) ->
            when {
                k.startsWith("r/") -> FeedRecord.decode(v as? String)?.let { recs[k.substring(2)] = it }
                k.startsWith("p/") -> (v as? String)?.let { pk[k.substring(2)] = it }
            }
        }
        book.load(recs, pk)
        // Trim anything left over from a larger bound.
        val keep = prefs.all.keys.filter { (it.startsWith("r/") && book.record(it.substring(2)) == null) || (it.startsWith("p/") && book.pick(it.substring(2)) == null) }
        if (keep.isNotEmpty()) prefs.edit().apply { keep.forEach { remove(it) } }.apply()
    }

    @Synchronized fun record(id: String) = book.record(id)
    @Synchronized fun pick(group: String) = book.pick(group)

    @Synchronized fun put(id: String, r: FeedRecord) {
        if (id.length > FeedBook.MAX_KEY) return
        if (book.record(id) == r) return
        val gone = book.put(id, r)
        prefs.edit().putString("r/$id", r.encode()).apply { gone.forEach { remove("r/$it") } }.apply()
    }

    @Synchronized fun setPick(group: String, id: String?) {
        if (group.length > FeedBook.MAX_KEY || book.pick(group) == id) return
        val gone = book.setPick(group, id)
        prefs.edit().apply { if (id == null) remove("p/$group") else putString("p/$group", id); gone.forEach { remove("p/$it") } }.apply()
    }
}
