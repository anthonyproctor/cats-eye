package me.proctor.shieldplayer

/**
 * 1.18 Playback doctor (owner-approved spec). When live TV keeps pausing, the player shows one plain line saying what's
 * likely wrong and one button that fixes it; Settings > Playback > Playback doctor runs the same check on demand.
 * Everything here is pure and unit tested (PlaybackDoctorTest); the Android parts are in NetLink.kt and the UI in
 * ui/PlaybackDoctorUi.kt. All user-facing words are plain, with no dashes.
 */

/**
 * Counts rebuffers on one channel. [THRESHOLD] in [WINDOW_MS] means "this keeps pausing".
 *
 * Why 3 in 2 minutes: one pause when a channel starts, or after a network blip, is normal and the reconnect logic
 * already handles a drop. A second one can still be chance. A third inside two minutes is a pause every 40 s or so,
 * which a viewer has certainly noticed and which won't fix itself, so it's worth one line on screen. The window is
 * short so that an isolated hiccup an hour later never adds up to a hint. Pauses in the first [SETTLE_MS] after a
 * tune are the start, not a stall, and aren't counted. It fires once per channel tune ([fired]).
 */
class StallCounter(private val threshold: Int = THRESHOLD, private val windowMs: Long = WINDOW_MS) {
    private val times = ArrayDeque<Long>()
    private var tunedAt = Long.MIN_VALUE
    var fired = false; private set

    /** A new channel (or feed) started at [nowMs]: the count starts over. */
    fun tuned(nowMs: Long) { times.clear(); tunedAt = nowMs; fired = false }

    /** One rebuffer or freeze at [nowMs]. True exactly once, when this channel crosses the threshold. */
    fun stall(nowMs: Long): Boolean {
        if (tunedAt != Long.MIN_VALUE && nowMs - tunedAt < SETTLE_MS) return false
        times.addLast(nowMs)
        while (times.isNotEmpty() && nowMs - times.first() > windowMs) times.removeFirst()
        if (fired || times.size < threshold) return false
        fired = true
        return true
    }

    val recent: Int get() = times.size

    companion object {
        const val THRESHOLD = 3
        const val WINDOW_MS = 120_000L
        const val SETTLE_MS = 5_000L
    }
}

/**
 * 1.18 review MED 2: one pause counts once. A pause is one trip from playing into buffering and back to playing; a
 * freeze the player never reports as buffering counts once too. Buffering the app starts itself (its reconnect after
 * a freeze or an error, the HLS fallback) belongs to the pause already counted, or to no pause at all, and never
 * counts again. Call [ready] when the picture plays, [restart] before the app's own stop and prepare, [reset] on a tune.
 */
class PauseCycle {
    private var inPause = false
    private var appRestart = false

    fun reset() { inPause = false; appRestart = false }
    fun ready() { inPause = false; appRestart = false }
    fun restart() { appRestart = true }

    /** The player went into buffering. True when this starts a new pause worth counting. */
    fun buffering(): Boolean {
        if (inPause) return false
        inPause = true
        return !appRestart
    }

    /** The stall watch saw no progress while it should be playing. True when that's a new pause. */
    fun freeze(): Boolean {
        if (inPause) return false
        inPause = true
        return true
    }
}

/** How this TV reaches the home network, as far as Android lets the app see. */
data class NetLink(val kind: Kind, val band: Band? = null, val rssi: Int? = null, val linkMbps: Int? = null) {
    enum class Kind { WIFI, ETHERNET, NONE, UNKNOWN }
    enum class Band(val label: String) { GHZ_2_4("2.4 GHz"), GHZ_5("5 GHz"), GHZ_6("6 GHz") }

    val weakWifi get() = kind == Kind.WIFI && rssi != null && rssi <= Doctor.WEAK_RSSI
    val slowBand get() = kind == Kind.WIFI && band == Band.GHZ_2_4

    companion object {
        val UNKNOWN = NetLink(Kind.UNKNOWN)

        /** The band from a Wi-Fi frequency in MHz (null when Android didn't say). */
        fun bandOf(mhz: Int?): Band? = when {
            mhz == null || mhz <= 0 -> null
            mhz in 2_400..2_500 -> Band.GHZ_2_4
            mhz in 4_900..5_900 -> Band.GHZ_5
            mhz in 5_925..7_125 -> Band.GHZ_6
            else -> null
        }
    }
}

/**
 * Speed during playback, from what arrived and how much picture it was. Samples (wall clock, bytes arrived so far,
 * media buffered so far) once a second; [arrivingBps] is what came in per real second, [neededBps] what the stream
 * uses per second of picture. When the first falls short of the second, the buffer drains and the picture pauses.
 * A reconnect (the media position going back) starts the window over.
 */
class RateWindow(private val spanMs: Long = 30_000L) {
    private data class S(val wallMs: Long, val bytes: Long, val mediaMs: Long)
    private val samples = ArrayDeque<S>()
    var neededBps = 0L; private set

    fun reset() { samples.clear(); neededBps = 0 }

    fun sample(wallMs: Long, bytes: Long, mediaMs: Long) {
        val last = samples.lastOrNull()
        if (last != null && (mediaMs < last.mediaMs || bytes < last.bytes)) samples.clear() // reconnected: a fresh start
        samples.addLast(S(wallMs, bytes, mediaMs))
        while (samples.size > 2 && wallMs - samples.first().wallMs > spanMs) samples.removeFirst()
        val first = samples.first()
        val dMedia = mediaMs - first.mediaMs
        // Needs a few seconds of picture to say; keeps the last good figure through a pause (nothing buffered then).
        if (dMedia >= 3_000) neededBps = (bytes - first.bytes) * 8_000 / dMedia
    }

    val arrivingBps: Long get() {
        if (samples.size < 2) return 0
        val a = samples.first(); val b = samples.last()
        val dWall = b.wallMs - a.wallMs
        return if (dWall < 3_000) 0 else (b.bytes - a.bytes) * 8_000 / dWall
    }
}

/** The fixes the player's one button can make. */
enum class DoctorFix { LIGHTER_FEED, BIGGER_BUFFER, RECONNECT }

/** One line and one button. [feedId] is the lighter feed to switch to, for [DoctorFix.LIGHTER_FEED]. */
data class DoctorAdvice(val line: String, val button: String, val fix: DoctorFix, val feedId: String? = null)

/** What the doctor page shows for one thing it checked: what it found and a plain verdict. */
data class Verdict(val label: String, val value: String, val verdict: String, val ok: Boolean?)

object Doctor {
    /** Signal at or below this (dBm) is weak for streaming. Android's own "fair" starts around -67. */
    const val WEAK_RSSI = -72
    const val GOOD_RSSI = -62
    /**
     * Arriving below 80% of what the stream needs is falling behind. On the garage Shield a channel that played without
     * a pause measured 5.1 against 5.7 Mbps (89%), so the first cut (90%) called a fine stream short; 80% leaves room
     * for that noise. A truly short link drains the buffer and pauses, which the stall count sees anyway.
     */
    const val SHORT_RATIO = 0.8
    /** At or above this share it's plainly keeping up; between the two it's about even. */
    const val EVEN_RATIO = 0.95

    fun short(arrivingBps: Long, neededBps: Long) = arrivingBps > 0 && neededBps > 0 && arrivingBps < neededBps * SHORT_RATIO

    /**
     * The line and button for a channel that keeps pausing. [bufferSetByHand]: the viewer chose this channel's buffer
     * in Player tools, so the buffer fix isn't offered (it couldn't take effect). [lighter]: a lighter feed of this channel (id to name),
     * when there is one. [autoRaised]: Cats Eye just gave this channel a bigger buffer because it stalls a lot.
     */
    fun advise(link: NetLink, arrivingBps: Long, neededBps: Long, buffer: BufferPreset, lighter: Pair<String, String>?, autoRaised: Boolean = false,
               bufferSetByHand: Boolean = false): DoctorAdvice {
        val isShort = short(arrivingBps, neededBps)
        val cause = when {
            link.weakWifi -> "Your Wi-Fi signal is weak"
            link.slowBand && isShort -> "This TV is on 2.4 GHz Wi-Fi, which is slower"
            else -> null
        }
        // Review MED 3: a buffer the viewer set by hand wins over the doctor's, so the doctor never offers one then.
        val canBuffer = !bufferSetByHand && buffer != BufferPreset.STEADY
        return when {
            isShort && lighter != null -> DoctorAdvice(
                if (cause != null) "$cause, so this channel can't keep up." else "Your connection can't keep up with this channel.",
                "Use a lighter feed", DoctorFix.LIGHTER_FEED, lighter.first)
            autoRaised && canBuffer -> DoctorAdvice("This channel pauses a lot, so it now gets a bigger buffer.", "Apply it now", DoctorFix.BIGGER_BUFFER)
            canBuffer -> DoctorAdvice(
                (cause?.let { "$it. " } ?: if (isShort) "Your connection is barely keeping up. " else "This channel keeps pausing. ") + "A bigger buffer should help.",
                "Use a bigger buffer", DoctorFix.BIGGER_BUFFER)
            lighter != null -> DoctorAdvice("This channel keeps pausing even with a big buffer. A lighter feed may play smoother.",
                "Use a lighter feed", DoctorFix.LIGHTER_FEED, lighter.first)
            else -> DoctorAdvice(cause?.let { "$it. A cable or 5 GHz Wi-Fi should help." }
                ?: "This channel keeps pausing. The provider may be having trouble.", "Reconnect", DoctorFix.RECONNECT)
        }
    }

    /**
     * A lighter feed of the same channel than [currentId]: lower picture (measured, else from its name's tag), the
     * best of those by the usual feed ranking. Null when there's none or the current feed's height isn't known.
     */
    fun lighterFeed(group: FeedGroup?, currentId: String?, records: (String) -> FeedRecord?): Channel? {
        if (group == null || currentId == null) return null
        fun height(c: Channel) = records(c.streamId)?.height?.takeIf { it > 0 } ?: FeedNames.tagHeight(FeedNames.parse(c.name).tags)
        val cur = group.members.firstOrNull { it.streamId == currentId } ?: return null
        val h = height(cur).takeIf { it > 0 } ?: return null
        val lower = group.members.filter { it.streamId != currentId && height(it) in 1 until h }
        if (lower.isEmpty()) return null
        val ranked = FeedRanking.rank(lower, records)
        // Prefer the sharpest picture still under the current one, among the ones that haven't stalled worst.
        return ranked.filter { (records(it.streamId)?.stalls ?: 0) == (records(ranked.first().streamId)?.stalls ?: 0) }.maxByOrNull { height(it) } ?: ranked.first()
    }

    // ---------------------------------------------------------------- the doctor page's verdicts

    fun wifiVerdict(link: NetLink): Verdict = when (link.kind) {
        NetLink.Kind.ETHERNET -> Verdict("Connection", "Wired (Ethernet)", "The best connection there is.", true)
        NetLink.Kind.NONE -> Verdict("Connection", "Not connected", "This TV isn't on a network right now.", false)
        NetLink.Kind.UNKNOWN -> Verdict("Connection", "Unknown", "Cats Eye can't read the Wi-Fi details on this TV.", null)
        NetLink.Kind.WIFI -> {
            val value = listOfNotNull("Wi-Fi", link.band?.label, link.rssi?.let { "signal ${signalWords(it)} ($it dBm)" }, link.linkMbps?.takeIf { it > 0 }?.let { "link $it Mbps" })
                .joinToString(", ")
            when {
                link.weakWifi -> Verdict("Connection", value, "Weak. Move the router closer, or use a network cable.", false)
                link.slowBand -> Verdict("Connection", value, "2.4 GHz is slower and busier. Use 5 GHz or a cable if you can.", false)
                link.rssi == null -> Verdict("Connection", value, "Connected. Android didn't say how strong the signal is.", null)
                link.rssi >= GOOD_RSSI -> Verdict("Connection", value, "Good.", true)
                else -> Verdict("Connection", value, "Fair. Fine for HD; 4K may pause.", true)
            }
        }
    }

    fun signalWords(rssi: Int) = when { rssi >= GOOD_RSSI -> "strong"; rssi > WEAK_RSSI -> "fair"; else -> "weak" }

    fun speedVerdict(last: LastStream?): Verdict {
        if (last == null || (last.arrivingBps <= 0 && last.neededBps <= 0)) return Verdict("Speed", "Not measured yet", "Watch a live channel for a minute, then check again.", null)
        val got = StreamInfo.mbps(last.arrivingBps); val need = StreamInfo.mbps(last.neededBps)
        val value = when {
            last.neededBps > 0 && last.arrivingBps > 0 -> "$got arriving, the stream needed $need"
            last.arrivingBps > 0 -> "$got arriving"
            else -> "The stream needed $need"
        } + (last.channel?.let { " ($it)" } ?: "")
        return when {
            short(last.arrivingBps, last.neededBps) -> Verdict("Speed", value, "Falling behind. Try a lighter feed, a cable, or 5 GHz Wi-Fi.", false)
            last.neededBps > 0 && last.arrivingBps >= last.neededBps * EVEN_RATIO -> Verdict("Speed", value, "Keeping up.", true)
            last.neededBps > 0 && last.arrivingBps > 0 -> Verdict("Speed", value, "About even. Fine unless it keeps pausing.", true)
            else -> Verdict("Speed", value, "Not enough to judge yet.", null)
        }
    }

    fun bufferVerdict(raisedChannels: Int): Verdict = if (raisedChannels == 0)
        Verdict("Buffer", "Normal for every channel", "Fine. Channels that keep pausing get a bigger one on their own.", true)
    else Verdict("Buffer", "Bigger on $raisedChannels channel" + (if (raisedChannels == 1) "" else "s"),
        "Cats Eye raised it because " + (if (raisedChannels == 1) "that channel" else "those channels") + " kept pausing.", true)
}

/** What the last live stream showed, for the doctor page (kept on this TV only). */
data class LastStream(val channel: String?, val arrivingBps: Long, val neededBps: Long, val atSec: Long) {
    fun encode(): String = listOf(arrivingBps, neededBps, atSec, (channel ?: "").replace('\n', ' ').take(60)).joinToString("\n")

    companion object {
        fun decode(s: String?): LastStream? = runCatching {
            val p = s!!.split('\n', limit = 4)
            LastStream(p[3].ifBlank { null }, p[0].toLong(), p[1].toLong(), p[2].toLong())
        }.getOrNull()
    }
}

/**
 * Per channel buffer memory (pure; [BufferStore] persists it). A channel that hits the stall threshold on two
 * separate viewings within [WEEK_SEC], or whose "Use a bigger buffer" button was pressed, gets the bigger buffer
 * from then on. Bounded: at most [MAX] channels, the least recently stalled dropped first, and an entry not stalled
 * for [FORGET_SEC] is forgotten (the channel goes back to normal). Resettable from the doctor page.
 */
class BufferMemory(val max: Int = MAX) {
    data class Entry(val episodes: Int, val lastSec: Long, val raised: Boolean) {
        fun encode() = "$episodes,$lastSec,${if (raised) 1 else 0}"
        companion object {
            fun decode(s: String?): Entry? = runCatching { val p = s!!.split(','); if (p.size != 3) null else Entry(p[0].toInt(), p[1].toLong(), p[2] == "1") }.getOrNull()
        }
    }

    private val map = LinkedHashMap<String, Entry>(16, 0.75f, false)

    val size get() = map.size
    fun get(id: String): Entry? = map[id]
    fun raisedCount(nowSec: Long): Int = map.values.count { it.raised && nowSec - it.lastSec <= FORGET_SEC }

    /** True when [id] should play with the bigger buffer now. */
    fun raised(id: String, nowSec: Long): Boolean = map[id]?.let { it.raised && nowSec - it.lastSec <= FORGET_SEC } == true

    /** A stall episode (the threshold crossed) on [id]. Returns the evicted ids and whether this raised it. */
    fun episode(id: String, nowSec: Long): Pair<Boolean, List<String>> {
        val old = map[id]?.takeIf { nowSec - it.lastSec <= WEEK_SEC }
        val n = (old?.episodes ?: 0) + 1
        val wasRaised = map[id]?.let { it.raised && nowSec - it.lastSec <= FORGET_SEC } == true
        val raise = wasRaised || n >= EPISODES_TO_RAISE
        return (raise && !wasRaised) to put(id, Entry(n, nowSec, raise))
    }

    /** The viewer chose this channel's buffer by hand: the doctor's entry goes (review MED 3). */
    fun forget(id: String): Boolean = map.remove(id) != null

    /** The viewer pressed "Use a bigger buffer". */
    fun raise(id: String, nowSec: Long): List<String> = put(id, Entry((map[id]?.episodes ?: 0).coerceAtLeast(1), nowSec, true))

    fun clear(): List<String> = map.keys.toList().also { map.clear() }

    /** Loads stored entries, dropping expired ones; returns ids to delete from storage. */
    fun load(entries: Map<String, Entry>, nowSec: Long): List<String> {
        val gone = ArrayList<String>()
        entries.entries.sortedBy { it.value.lastSec }.forEach { (k, e) ->
            if (k.length > MAX_KEY || nowSec - e.lastSec > FORGET_SEC) gone += k else gone += put(k, e)
        }
        return gone
    }

    private fun put(id: String, e: Entry): List<String> {
        map.remove(id); map[id] = e // newest last
        val gone = ArrayList<String>()
        while (map.size > max) { val k = map.keys.first(); map.remove(k); gone += k }
        return gone
    }

    companion object {
        const val MAX = 100
        const val MAX_KEY = 120
        const val EPISODES_TO_RAISE = 2
        const val WEEK_SEC = 7 * 86_400L
        const val FORGET_SEC = 30 * 86_400L
    }
}

/** The buffer a channel plays with: the viewer's own per-channel choice wins; else the doctor's memory; else normal. */
fun effectiveBuffer(manual: BufferPreset, doctorRaised: Boolean): BufferPreset =
    if (manual != BufferPreset.NORMAL) manual else if (doctorRaised) BufferPreset.STEADY else BufferPreset.NORMAL

/** 1.18 review LOW 6: the remote keys that reach the live player while the doctor's card is up (and close it). */
object PlaybackDoctorKeys {
    private val PASS = setOf(
        android.view.KeyEvent.KEYCODE_CHANNEL_UP, android.view.KeyEvent.KEYCODE_CHANNEL_DOWN, android.view.KeyEvent.KEYCODE_LAST_CHANNEL,
        android.view.KeyEvent.KEYCODE_MEDIA_PREVIOUS, android.view.KeyEvent.KEYCODE_MEDIA_FAST_FORWARD, android.view.KeyEvent.KEYCODE_MEDIA_REWIND,
        android.view.KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, android.view.KeyEvent.KEYCODE_GUIDE, android.view.KeyEvent.KEYCODE_INFO,
    ) + (android.view.KeyEvent.KEYCODE_0..android.view.KeyEvent.KEYCODE_9) + (android.view.KeyEvent.KEYCODE_NUMPAD_0..android.view.KeyEvent.KEYCODE_NUMPAD_9)

    fun passesCard(keyCode: Int) = keyCode in PASS
}
