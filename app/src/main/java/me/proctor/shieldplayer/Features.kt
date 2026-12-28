package me.proctor.shieldplayer

import me.proctor.shieldplayer.sync.Json

/** Lineup trimming: hide categories and languages everywhere (guide, search, home, Live). Rules per profile. */
object Lineup {
    private val prefixes = mapOf(
        "us" to "en", "usa" to "en", "uk" to "en", "ca" to "en", "au" to "en", "ie" to "en", "nz" to "en", "en" to "en", "eng" to "en",
        "fr" to "fr", "es" to "es", "mx" to "es", "latino" to "es", "de" to "de", "it" to "it", "pt" to "pt", "br" to "pt", "nl" to "nl",
        "ar" to "ar", "arabic" to "ar", "tr" to "tr", "pl" to "pl", "ru" to "ru", "in" to "hi", "pk" to "ur", "gr" to "el", "ro" to "ro",
        "french" to "fr", "spanish" to "es", "german" to "de", "italian" to "it", "portuguese" to "pt", "polish" to "pl", "greek" to "el",
        "english" to "en", "filipino" to "tl", "chinese" to "zh", "caribbean" to "en",
    )

    /** "FR | Sports", "UK: News", "SPANISH", "LATINO MOVIES" -> language code, or null when the name doesn't say. */
    fun language(categoryName: String): String? {
        val words = categoryName.lowercase().split(Regex("[^a-z0-9]+")).filter { it.isNotEmpty() }
        val first = words.firstOrNull() ?: return null
        prefixes[first]?.let { return it }
        return words.firstNotNullOfOrNull { w -> prefixes[w]?.takeIf { w.length > 3 } }
    }

    /**
     * [hiddenCategories]/[hiddenLanguages]/[keepOnly]: the original lineup trimming (any kind, by name).
     * 1.14: [hiddenSections] are "l:", "m:" or "s:" plus the [key] of one Live, Movies or Shows section, and
     * [hiddenPrefixes] are country or language prefixes ("AR", "FR") that hide every section under them in all three,
     * including sections the provider adds later.
     */
    data class Rules(
        val hiddenCategories: Set<String>, val hiddenLanguages: Set<String>, val keepOnly: String?,
        val hiddenSections: Set<String> = emptySet(), val hiddenPrefixes: Set<String> = emptySet(),
        /** Sections shown again by hand although their prefix is hidden (Recently added's "Show"). */
        val shownSections: Set<String> = emptySet(),
        /**
         * 1.48: sections shown by hand although a language rule (English only) hides them. A record of its own: up to 1.47
         * [shownSections] never beat a language rule, so what's in there already mustn't start to.
         */
        val shownForeign: Set<String> = emptySet(),
    ) {
        fun hides(categoryName: String): Boolean = hidesByName(categoryName) || hidesByLanguage(categoryName)
        /** Hidden one at a time, by its name. */
        fun hidesByName(categoryName: String): Boolean = key(categoryName) in hiddenCategories
        /** Hidden because of its language: English only, or a hidden language. */
        fun hidesByLanguage(categoryName: String): Boolean {
            val lang = language(categoryName) ?: return false
            return lang in hiddenLanguages || (keepOnly != null && lang != keepOnly)
        }
        /** For the lists that go by name alone: hidden by a language rule, and not shown again by hand in Live, Movies or Shows. */
        fun languageHidesName(categoryName: String): Boolean = hidesByLanguage(categoryName) && "lms".none { sectionKey(it, categoryName) in shownForeign }

        /** Everything that hides a section of [kind] ('l', 'm' or 's'): the old rules, the section itself, or its prefix. */
        fun hidesSection(kind: Char, categoryName: String): Boolean =
            hidesByName(categoryName) || sectionKey(kind, categoryName).let { k -> k in hiddenSections || (k !in shownForeign && hidesByLanguage(categoryName)) ||
                (k !in shownSections && hiddenByPrefix(categoryName)) }

        fun hiddenByPrefix(categoryName: String): Boolean = hiddenPrefixes.isNotEmpty() && SectionPrefix.of(categoryName)?.let { it in hiddenPrefixes } == true

        fun withSection(kind: Char, categoryName: String, hide: Boolean): Rules {
            val k = sectionKey(kind, categoryName)
            // Showing a section also lifts an old any-kind hide of the same name, so "Show" always works.
            return if (hide) copy(hiddenSections = (hiddenSections + k).take(MAX_SECTIONS).toSet(), shownSections = shownSections - k, shownForeign = shownForeign - k)
                else copy(hiddenSections = hiddenSections - k, hiddenCategories = hiddenCategories - key(categoryName),
                    shownSections = if (hiddenByPrefix(categoryName)) (shownSections + k).take(MAX_SECTIONS).toSet() else shownSections,
                    shownForeign = if (hidesByLanguage(categoryName)) (shownForeign + k).take(MAX_SECTIONS).toSet() else shownForeign)
        }

        fun withPrefix(prefix: String, hide: Boolean): Rules {
            val p = prefix.trim().uppercase().take(8)
            if (p.isEmpty()) return this
            // Hiding a prefix again starts clean: earlier one-off exceptions under it are dropped.
            return if (hide) copy(hiddenPrefixes = (hiddenPrefixes + p).take(MAX_PREFIXES).toSet(),
                shownSections = shownSections.filter { k -> SectionPrefix.of(k.substringAfter(':')) != p }.toSet())
                else copy(hiddenPrefixes = hiddenPrefixes - p)
        }

        /**
         * The original lineup record (`p/<profile>/lineup/rules`), in exactly the shape 1.13 and older write. The 1.14
         * rules live in their own record ([hideJson], `lineup/hide`) that older TVs never write, so an older TV saving
         * its lineup can't wipe them (it replaces the whole rules record and drops fields it doesn't know).
         */
        fun toJson() = Json.obj("cats" to hiddenCategories.sorted(), "langs" to hiddenLanguages.sorted(), "only" to keepOnly)

        /** The 1.14 hide rules, for `p/<profile>/lineup/hide`. */
        fun hideJson() = Json.obj("v" to 1, "secs" to hiddenSections.sorted(), "pfx" to hiddenPrefixes.sorted(), "show" to shownSections.sorted())

        /** 1.48: [shownForeign], for `p/<profile>/lineup/show` (older TVs don't know it, so they can't wipe it). */
        fun showJson() = Json.obj("v" to 1, "show" to shownForeign.sorted())
    }

    val NONE = Rules(emptySet(), emptySet(), null)

    const val MAX_SECTIONS = 3_000
    const val MAX_PREFIXES = 200

    fun key(categoryName: String) = categoryName.trim().lowercase()
    fun sectionKey(kind: Char, categoryName: String) = "$kind:" + key(categoryName)

    /**
     * [json]: the rules record. [hide]: the 1.14 hide record; when it exists it alone carries the section, prefix and
     * shown-again sets (whatever an older TV did to the rules record). Without one, those sets are read from the
     * rules record (a 1.14 pre-release wrote them there), so nothing hidden is lost on the way.
     */
    fun parse(json: String?, hide: String? = null, show: String? = null): Rules {
        val m = Json.parseObj(json)
        val h = Json.parseObj(hide) ?: m
        fun set(o: Map<*, *>?, k: String, cap: Int = 20_000) = (o?.get(k) as? List<*>)?.asSequence()?.mapNotNull { it as? String }?.take(cap)?.toSet().orEmpty()
        val foreign = set(Json.parseObj(show), "show", MAX_SECTIONS)
        if (m == null && h == null && foreign.isEmpty()) return NONE
        return Rules(set(m, "cats"), set(m, "langs"), m?.let { Json.s(it, "only") }, set(h, "secs", MAX_SECTIONS),
            set(h, "pfx", MAX_PREFIXES).map { it.trim().uppercase().take(8) }.filter { it.isNotEmpty() }.toSet(), set(h, "show", MAX_SECTIONS), foreign)
    }

    /** Presets. */
    fun englishOnly(r: Rules) = r.copy(keepOnly = "en")
    fun hideLoops(r: Rules, allCategories: List<String>) = r.copy(hiddenCategories = r.hiddenCategories + allCategories.filter { isLoop(it) }.map(::key))
    fun isLoop(name: String) = Regex("""24\s*/\s*7|\b24-7\b|\bloop""", RegexOption.IGNORE_CASE).containsMatchIn(name)
}

/** Live stream health: a stall is no progress for [stallMs] while it should be playing. Retries back off. */
class StallDetector(private val stallMs: Long = 10_000) {
    private var lastPos = -1L
    private var lastChange = 0L

    /** Feed the playback position once a second. Returns true when the stream looks frozen. */
    fun tick(positionMs: Long, now: Long, playing: Boolean): Boolean {
        if (!playing || positionMs != lastPos) { lastPos = positionMs; lastChange = now; return false }
        return now - lastChange >= stallMs
    }

    fun reset(now: Long) { lastPos = -1; lastChange = now }

    companion object {
        const val MAX_TRIES = 4
        /** 1 s, 2 s, 4 s, 8 s. */
        fun backoffMs(attempt: Int) = 1000L shl attempt.coerceIn(0, 4)
    }
}

/**
 * How many times a stream may reconnect by itself. The quick-retry count resets only after [healthyMs] of good
 * playback (a stream that comes up and dies every few seconds isn't "fixed"), and there's an overall cap per
 * stream, after which the viewer gets the friendly error instead of an endless loop.
 */
class RecoveryBudget(private val healthyMs: Long = 60_000, private val totalCap: Int = 12, private val maxTries: Int = StallDetector.MAX_TRIES) {
    var tries = 0; private set
    var total = 0; private set
    private var healthySince = -1L

    fun canTry() = tries < maxTries && total < totalCap
    /** Call before each reconnect; returns the backoff to wait. */
    fun use(): Long { val wait = StallDetector.backoffMs(tries); tries++; total++; healthySince = -1; return wait }
    fun ready(now: Long) { if (healthySince < 0) healthySince = now }
    fun unhealthy() { healthySince = -1 }
    /** Once a second while playing. */
    fun tick(now: Long) { if (healthySince >= 0 && now - healthySince >= healthyMs) tries = 0 }
    fun reset() { tries = 0; total = 0; healthySince = -1 }
}

/** In-app updates from GitHub releases. */
object Updates {
    data class Release(val version: String, val apkUrl: String, val notes: String?)

    /** "1.10" > "1.9" > "1.8.1" > "1.8". A leading "v" is ignored. */
    fun newer(candidate: String, current: String): Boolean {
        fun parts(v: String) = v.trim().removePrefix("v").split('.', '-', ' ').mapNotNull { it.toIntOrNull() }
        val a = parts(candidate); val b = parts(current)
        for (i in 0 until maxOf(a.size, b.size)) {
            val x = a.getOrElse(i) { 0 }; val y = b.getOrElse(i) { 0 }
            if (x != y) return x > y
        }
        return false
    }

    /** Parses the GitHub "latest release" JSON: tag_name and the first .apk asset. */
    fun parseLatest(json: String, allowHttp: Boolean = false): Release? {
        val m = Json.parseObj(json) ?: return null
        val tag = Json.s(m, "tag_name") ?: return null
        val apk = (m["assets"] as? List<*>)?.filterIsInstance<Map<*, *>>()?.firstOrNull { (Json.s(it, "name") ?: "").endsWith(".apk") }
            ?.let { Json.s(it, "browser_download_url") } ?: return null
        if (!apk.startsWith("https://") && !(allowHttp && apk.startsWith("http://"))) return null
        return Release(tag.removePrefix("v"), apk, Json.s(m, "body"))
    }

    const val MAX_APK = 200L * 1024 * 1024

    /** The version code decides, not the name: strictly newer only. */
    fun newerCode(download: Long, installed: Long) = download > installed

    /**
     * Same signer: the installed app's current certificate(s) must all be vouched for by the download (its signers,
     * or its rotation history when the key was rotated).
     */
    fun sameSigner(installed: Set<String>, download: Set<String>) = download.isNotEmpty() && installed.isNotEmpty() && download.containsAll(installed)
}

/** Recent problems, for "Report a problem". Never holds URLs, logins or tokens: only kinds, codes and times. */
object ErrorLog {
    data class Entry(val at: Long, val where: String, val what: String)
    private val entries = ArrayDeque<Entry>()

    @Synchronized fun add(where: String, what: String, at: Long = System.currentTimeMillis()) {
        entries.addLast(Entry(at, where.take(40), redact(what).take(160)))
        while (entries.size > 30) entries.removeFirst()
    }

    @Synchronized fun all(): List<Entry> = entries.toList()

    /** Strips anything that looks like a URL, an IP:port, a token or a key=value secret. */
    fun redact(s: String): String = s
        .replace(Regex("""[a-zA-Z][a-zA-Z0-9+.-]*://\S+"""), "<url>")
        // Review 1.22 A-N6: user:pass@host, a scheme-less host:port/path (the Xtream form), and IPv6 literals.
        .replace(Regex("""[\w.%+-]+:[^\s@/]+@[\w.-]+"""), "<login>@<host>")
        .replace(Regex("""\b[\w-]+(\.[\w-]+)+:\d{2,5}/\S*"""), "<url>")
        .replace(Regex("""\b(?:[0-9a-fA-F]{1,4}:){3,7}[0-9a-fA-F]{1,4}\b"""), "<ip>")
        .replace(Regex("""\b\d{1,3}(\.\d{1,3}){3}(:\d+)?\b"""), "<ip>")
        .replace(Regex("""(?i)(password|passwd|pass|token|key|username|user)=\S+"""), "$1=<redacted>")
        .replace(Regex("""\b[A-Za-z0-9_-]{24,}\b"""), "<id>")

    fun report(fields: Map<String, Any?>): String = Json.obj(fields.entries.map { it.key to it.value } +
        listOf("errors" to all().map { mapOf("at" to it.at, "where" to it.where, "what" to it.what) }))
}

/** Sleep timer choices. End of episode is a flag; the rest are minutes. */
object SleepTimer {
    val CHOICES = listOf(15, 30, 60, 90)
    const val WARN_MS = 60_000L
    const val EPISODE_END = -1

    /** Whole minutes left, rounded up: 90 right after 90 is picked (it said 91, and the next press started over at 15). */
    fun minutesLeft(endsAt: Long, now: Long): Int = ((endsAt - now + 59_999) / 60_000).toInt().coerceAtLeast(1)

    /** What the next press sets: 15, 30, 60, 90, the episode's end ([EPISODE_END], movies and episodes), then off (null). */
    fun next(endsAt: Long?, atEpisodeEnd: Boolean, episode: Boolean, now: Long): Int? {
        if (atEpisodeEnd) return null
        val left = minutesLeft(endsAt ?: return CHOICES.first(), now)
        return CHOICES.firstOrNull { it >= left }?.let { cur -> CHOICES.firstOrNull { it > cur } } ?: if (episode) EPISODE_END else null
    }

    /** What to show: null (nothing), "warning", or "sleep". */
    fun state(endsAt: Long?, now: Long): String? = when {
        endsAt == null -> null
        now >= endsAt -> "sleep"
        endsAt - now <= WARN_MS -> "warning"
        else -> null
    }
}
