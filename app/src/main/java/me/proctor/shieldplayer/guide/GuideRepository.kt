package me.proctor.shieldplayer.guide

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import me.proctor.shieldplayer.CategoryGroup
import me.proctor.shieldplayer.Channel
import me.proctor.shieldplayer.Credentials
import me.proctor.shieldplayer.DemoMode
import me.proctor.shieldplayer.Epg
import me.proctor.shieldplayer.EpgEntry
import me.proctor.shieldplayer.NowNext
import me.proctor.shieldplayer.XtreamClient
import java.io.BufferedWriter
import java.io.File
import java.io.FileOutputStream

/** One programme as the UI sees it. [list]/[index] point into XMLTV data (for the description); fallback rows have neither. */
data class GuideProgram(val start: Long, val stop: Long, val title: String, val list: ProgList?, val index: Int) {
    fun isOn(now: Long) = now in start until stop
}

/** Stats from the last refresh, for Settings and the stress report. */
data class GuideStats(val programmes: Int, val channels: Int, val parseMs: Long, val cacheBytes: Long, val source: String)

/**
 * Owns the guide: loads the disk cache, refreshes XMLTV when stale (or on "Update guide"), and falls back to
 * get_short_epg for on-screen channels without XMLTV data. Never logs URLs.
 */
class GuideRepository(private val ctx: Context, private val scope: CoroutineScope) {
    var data by mutableStateOf<GuideData?>(null)
        private set
    var updating by mutableStateOf(false)
        private set
    /** 1.49.2: the first guide is on its way and there's nothing to show meanwhile. */
    val firstLoad: Boolean get() = updating && data == null
    private var failed by mutableStateOf(false)
    /** For Settings. 1.49.2: the age is worked out as it's shown; it was written down once, and still said "6 h ago" a day later. */
    val status: String get() = when {
        updating -> "Updating guide…"
        failed -> "Couldn't update the guide. Showing what's cached." + data?.let { " " + describe(it) }.orEmpty()
        else -> describe(data)
    }
    var stats by mutableStateOf<GuideStats?>(null)
        private set
    /** Short EPG fallback by stream id (empty list = asked, nothing there). */
    val shortEpg = mutableStateMapOf<String, List<EpgEntry>>()

    private var creds: Credentials? = null
    private var dir: File? = null
    private var groups: List<CategoryGroup> = emptyList()
    private var job: Job? = null
    /** 1.49.2: the guide keeps itself up to date ([check]). Injected in tests; AppState says when something plays. */
    var playing: () -> GuideCache.Playing = { GuideCache.Playing.NOTHING }
    internal var foreground: () -> Boolean = { me.proctor.shieldplayer.game.GameData.foreground }
    internal var clock: () -> Long = System::currentTimeMillis
    internal var open: (Credentials) -> java.io.Reader? = { XtreamClient(it).openXmltv() }
    private var ticker: Job? = null
    private var soon: Job? = null
    private val retry = GuideRetry()
    /** When each channel was last asked for by [requestFallback]. */
    private val askedAt = HashMap<String, Long>()
    private val inflight = HashSet<String>()
    private val fetchLimit = Semaphore(2)

    // External EPG (1.12): its own cache next to the provider's, used only for channels the provider leaves empty.
    private var extData: GuideData? = null
    private var extMap: Map<String, String> = emptyMap()
    private var extLists: Set<ProgList> = emptySet()
    var extStatus by mutableStateOf("")
        private set
    /** The last refresh hit a cap; what was parsed is kept. */
    var trimmed by mutableStateOf(false)
        private set

    private fun useExt(g: GuideData?, map: Map<String, String>, logos: Map<String, String>) {
        extData = g
        extMap = map
        extLists = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<ProgList, Boolean>()).apply { g?.channels?.values?.let { addAll(it) } }
        LogoFill.logos.clear(); LogoFill.logos.putAll(logos)
    }

    fun start(c: Credentials, accountKey: String, g: List<CategoryGroup>) {
        creds = c
        groups = g
        dir = File(ctx.cacheDir, "guide/$accountKey")
        shortEpg.clear()
        inflight.clear(); askedAt.clear()
        job?.cancel(); soon?.cancel(); ticker?.cancel()
        updating = false; failed = false; trimmed = false; retry.ok() // (one cut short never said it had ended)
        ticker = scope.launch { while (true) { kotlinx.coroutines.delay(CHECK_MS); check() } }
        job = scope.launch {
            val cached = withContext(Dispatchers.IO) { dir?.let { GuideCache.read(it) } }
            data = cached
            val ext = withContext(Dispatchers.IO) { dir?.let { File(it, "ext") }?.let { e -> GuideCache.read(e) to ExternalEpg.readMap(e) } }
            if (ext != null && ExternalEpg.url(ctx) != null) useExt(ext.first, ext.second.first, ext.second.second) else useExt(null, emptyMap(), emptyMap())
            if (GuideCache.isDue(cached, clock(), GuideCache.Playing.NOTHING)) refreshNow()
        }
    }

    /**
     * 1.49.2: refreshes when it's due ([GuideCache.isDue]). It was looked at only as the app started, and a TV keeps the app running for days: the
     * guide ran out and every channel said "No guide information". Asked on every return to the front, when a player closes, and every
     * [CHECK_MS] in front. Never beside a running refresh, in the background, in preview, or sooner than [retry] allows after a
     * failure ("Update guide" does all but the first).
     */
    fun check() {
        if (creds == null || updating || job?.isActive == true || me.proctor.shieldplayer.preview.Preview.active || !foreground()) return
        if (retry.ready(clock()) && GuideCache.isDue(data, clock(), playing())) update()
    }

    fun update() {
        if (updating || job?.isActive == true) return // single-flight: never a second refresh beside one starting
        job = scope.launch { refreshNow() }
    }

    /**
     * After Clear cache (review LOW 5): a refresh already running finishes and then runs once more (it may have written
     * an index for files the clear removed); otherwise one starts now. Never a second refresh beside the first
     * (review 1.18-b LOW D: single-flight, periodic rule 2).
     */
    fun refreshAfterClear() {
        if (gate.ask(updating || job?.isActive == true)) update()
    }
    private val gate = RefreshGate()

    fun stop() {
        job?.cancel(); soon?.cancel(); ticker?.cancel()
        updating = false; failed = false
        data = null
        useExt(null, emptyMap(), emptyMap())
        creds = null
        shortEpg.clear()
    }

    private fun describe(d: GuideData?): String = when {
        d == null -> "No guide yet"
        d.programmeCount == 0 -> "Your provider sent no guide data"
        else -> {
            val mins = (clock() - d.fetchedAt) / 60_000
            val ago = when { mins < 1 -> "just now"; mins < 60 -> "$mins min ago"; else -> "${mins / 60} h ago" }
            "Guide data for ${d.channels.size} channels, ${d.programmeCount} programmes, updated $ago" + if (trimmed) " (guide trimmed)" else ""
        }
    }

    private suspend fun refreshNow() {
        val c = creds ?: return
        val d = dir ?: return
        updating = true
        val result = withContext(Dispatchers.IO) {
            val t0 = clock(); val had = data
            val now = t0 / 1000
            val wanted = groups.flatMap { it.channels }.mapNotNull { EpgKey.of(it.epgId) }.toHashSet()
            d.mkdirs()
            // A new description file; the old pair stays readable until the new index replaces the old (threat M8).
            val descFile = GuideCache.descFile(d)
            try {
                val stats = Xmltv.Stats()
                val builder = FileOutputStream(descFile).buffered(64 * 1024).use { descOut ->
                    val b = GuideBuilder(wanted, now - keepPastS(shiftHours), now + 3 * 86400 + 3600, descOut)
                    if (DemoMode.isDemo(c.server)) {
                        val xml = File(d, "demo.xml")
                        BufferedWriter(xml.writer(), 64 * 1024).use { DemoMode.writeXmltv(c.server, now, groups, it) }
                        xml.reader().buffered(64 * 1024).use { Xmltv.parse(it, b, stats) }
                        xml.delete()
                    } else {
                        open(c)?.use { Xmltv.parse(it, b, stats) }
                    }
                    b
                }
                // An empty, broken or cut-off download never replaces a good guide; an empty guide counts only as a
                // whole <tv>…</tv> (M2).
                if (!stats.usable(builder.kept)) throw java.io.IOException("no complete guide in the download")
                // Nor does an empty one while there's still a guide to show (1.49.2: nobody may be there to press Update guide again).
                if (builder.kept == 0 && had != null && had.ends > now) throw java.io.IOException("an empty guide")
                val g = builder.build(clock(), descFile)
                GuideCache.write(d, g); runCatching { me.proctor.shieldplayer.StorageGuard.refresh(ctx) } // 1.19 C5: the floor, after the biggest writer (review B N8: never fails the save)
                val bytes = GuideCache.idxFile(d).length() + descFile.length()
                Result.success(Triple(g, GuideStats(g.programmeCount, g.channels.size, clock() - t0, bytes, "xmltv"), builder.trimmed))
            } catch (e: Exception) {
                descFile.delete()
                Result.failure(e)
            }
        }
        result.onSuccess { (g, s, cut) ->
            data = g
            stats = s
            trimmed = cut
            failed = false; retry.ok()
            // The provider's four programmes for a channel with no guide of its own: asked again once they've run out, or came back empty.
            val at = clock() / 1000; shortEpg.entries.filter { (_, l) -> l.none { it.stop > at } }.map { it.key }.forEach { shortEpg.remove(it) }
        }.onFailure {
            failed = true
            retry.failed(clock())
            // Nothing left to show: tried again as soon as the wait is over, not at the next slow look.
            if (GuideCache.urgent(data, clock())) { soon?.cancel(); soon = scope.launch {
                do kotlinx.coroutines.delay(retry.waitMs(clock()) + 1_000) while (updating || job?.isActive == true) // (a refresh somebody asked for meanwhile)
                check()
            } }
        }
        me.proctor.shieldplayer.catchingNotCancel { refreshExternal() }
        updating = false
        // Asked again while this ran: once this job has ended (update() won't start beside a running job).
        if (gate.finished()) { val me = job; scope.launch { me?.join(); update() } }
    }

    /** Refreshes the external EPG for channels the provider's guide leaves empty. Keeps the last good copy on failure. */
    private suspend fun refreshExternal() {
        val url = ExternalEpg.url(ctx) ?: run { useExt(null, emptyMap(), emptyMap()); extStatus = ""; return }
        val d = dir?.let { File(it, "ext") } ?: return
        extStatus = "Updating the extra guide…"
        val provider = data
        val needs = groups.flatMap { it.channels }.distinctBy { it.streamId }
            .filter { ch -> provider?.list(ch.epgId)?.let { it.size > 0 } != true || ch.logo.isNullOrBlank() }
        val r = withContext(Dispatchers.IO) {
            d.mkdirs()
            val now = System.currentTimeMillis() / 1000
            val descFile = GuideCache.descFile(d)
            try {
                val m = ExternalEpg.Matcher(needs)
                val st = Xmltv.Stats()
                val b = FileOutputStream(descFile).buffered(64 * 1024).use { out ->
                    val b = GuideBuilder(m.wanted, now - keepPastS(shiftHours), now + 3 * 86400 + 3600, out)
                    Fetch.open(url, noPublicToPrivate = true)?.use { Xmltv.parse(it, b, st) { id, names, icon -> m.channel(id, names, icon) } }
                    b
                }
                if (!st.sawRoot || !st.sawEnd) throw java.io.IOException("not a complete XMLTV guide") // cut off: keep the last copy (M2)
                val g = b.build(System.currentTimeMillis(), descFile)
                ExternalEpg.writeMap(d, m)
                GuideCache.write(d, g); runCatching { me.proctor.shieldplayer.StorageGuard.refresh(ctx) } // 1.19 C5: the floor, after the biggest writer (review B N8: never fails the save)
                Result.success(Triple(g, m, b.trimmed))
            } catch (e: Exception) {
                descFile.delete()
                Result.failure(e)
            }
        }
        r.onSuccess { (g, m, cut) ->
            useExt(g, m.map.toMap(), m.logos.toMap())
            extStatus = "Extra guide: ${m.map.size} channels matched, ${m.logos.size} logos" + if (cut) " (trimmed)" else ""
        }.onFailure { e ->
            // The host only, never the address: it can carry a token.
            extStatus = "Couldn't update the extra guide from ${Fetch.hostOnly(url) ?: "that address"}" +
                (if (e is Fetch.Refused) " (${e.message})" else "") + ". Keeping the last copy."
        }
    }

    /** Settings: set or clear the external EPG address, then refresh. */
    fun setExternalUrl(url: String?) {
        ExternalEpg.setUrl(ctx, url)
        if (url == null) { useExt(null, emptyMap(), emptyMap()); extStatus = ""; dir?.let { File(it, "ext").deleteRecursively() } }
        update()
    }

    // ------------------------------------------------------------------ lookups

    /**
     * 1.18 "Guide off by an hour?": every guide time moved by this many hours (Settings > Live TV and guide). Applied
     * here, where every lookup passes, so the grid, now and next, Sports Now and replays all agree.
     */
    var shiftHours by androidx.compose.runtime.mutableIntStateOf(me.proctor.shieldplayer.LivePrefs.guideShiftHours(ctx))
        private set

    fun setShift(hours: Int) {
        val before = shiftHours
        me.proctor.shieldplayer.LivePrefs.setGuideShiftHours(ctx, hours)
        shiftHours = me.proctor.shieldplayer.LivePrefs.guideShiftHours(ctx)
        // Reminders follow the guide (review LOW 4): they were set on moved times, so they move by the change too.
        if (shiftHours != before) runCatching {
            val rs = me.proctor.shieldplayer.ReminderStore
            if (rs.save(ctx, rs.load(ctx).shifted((shiftHours - before) * 3600L))) me.proctor.shieldplayer.ui.ReminderUi.changed()
        }
        // A guide saved before the shift (or by 1.17, which kept only 6 h back) may not reach the as-sent times the
        // shift now looks up: fetch it again rather than show a blank "now".
        val d = data
        if (d != null && !covers(d.from, d.to, System.currentTimeMillis() / 1000, shiftHours)) update()
    }

    companion object {
        const val CHECK_MS = 30 * 60_000L
        /**
         * 1.18: programmes kept from this far back (as sent): the 6 h the guide always kept, plus a later shift when
         * one is set (review MED 1), so a shift of up to +12 h still finds what's on now. Sized by the shift actually
         * set (review 1.18-b MED A), never a flat 18 h: with no shift the guide keeps 6 h, as in 1.17, and doesn't spend
         * the 400,000-programme cap on history nobody reads. [setShift] refetches when a saved guide doesn't reach.
         */
        fun keepPastS(shiftHours: Int): Long = (6 + maxOf(0, shiftHours)) * 3600L

        /** Whether guide data kept for [from]..[to] (as sent) covers now and the next 6 h once moved by [shiftHours]. */
        fun covers(from: Long, to: Long, nowSec: Long, shiftHours: Int): Boolean {
            val s = shiftHours * 3600L
            return from <= nowSec - s - 3600 && to >= nowSec - s + 6 * 3600
        }
    }

    /** [max]: stop after this many (now and next need only the first few, not 12 hours of them). */
    fun programs(channel: Channel, from: Long, to: Long, max: Int = Int.MAX_VALUE): List<GuideProgram> {
        val s = shiftHours * 3600L
        if (s == 0L) return programsAsSent(channel, from, to, max)
        return programsAsSent(channel, from - s, to - s, max).map { it.copy(start = it.start + s, stop = it.stop + s) }
    }

    private fun programsAsSent(channel: Channel, from: Long, to: Long, max: Int): List<GuideProgram> {
        val d = data
        val list = d?.list(channel.epgId)
        if (d != null && list != null && list.size > 0) {
            val out = ArrayList<GuideProgram>()
            var i = list.firstEndingAfter(from)
            while (i < list.size && list.starts[i] < to && out.size < max) {
                out += GuideProgram(list.starts[i], list.stops[i], d.title(list, i), list, i)
                i++
            }
            return out
        }
        val ed = extData
        val el = extMap[channel.streamId]?.let { ed?.channels?.get(it) }
        if (ed != null && el != null && el.size > 0) {
            val out = ArrayList<GuideProgram>()
            var i = el.firstEndingAfter(from)
            while (i < el.size && el.starts[i] < to && out.size < max) { out += GuideProgram(el.starts[i], el.stops[i], ed.title(el, i), el, i); i++ }
            return out
        }
        return shortEpg[channel.streamId].orEmpty()
            .filter { it.stop > from && it.start < to }
            .map { GuideProgram(it.start, it.stop, it.title, null, -1) }
    }

    fun hasXmltv(channel: Channel) = data?.list(channel.epgId)?.let { it.size > 0 } == true ||
        extMap[channel.streamId]?.let { extData?.channels?.get(it) }?.let { it.size > 0 } == true

    private fun owner(l: ProgList) = if (l in extLists) extData else data

    fun nowNext(channel: Channel, nowSec: Long): NowNext? {
        // Programmes don't overlap (ProgList trims them), so now and next are within the first three.
        val p = programs(channel, nowSec - 1, nowSec + 12 * 3600, max = 3)
        val now = p.firstOrNull { it.isOn(nowSec) }
        val next = p.firstOrNull { it.start >= (now?.stop ?: nowSec) && it !== now }
        if (now == null && next == null) return null
        return NowNext(now?.let { EpgEntry(it.title, it.start, it.stop) }, next?.let { EpgEntry(it.title, it.start, it.stop) })
    }

    /** The programme's XMLTV category (1.14), or null (short EPG fallback rows have none). */
    fun category(p: GuideProgram): String? {
        val l = p.list ?: return null
        return owner(l)?.category(l, p.index)
    }

    /** The category of what starts on [channel] at [start]. */
    fun categoryAt(channel: Channel, start: Long): String? = programs(channel, start - 1, start + 1, max = 2).firstOrNull { it.start == start }?.let(::category)

    fun description(p: GuideProgram): String? {
        val l = p.list ?: return null
        return GuideIcons.desc(owner(l)?.description(l, p.index))
    }

    /** XMLTV programme art, when the guide has it. */
    fun icon(p: GuideProgram): String? {
        val l = p.list ?: return null
        // Marked strict: https public hosts only, checked at the fetch on every hop (threat-1.12 M9).
        return ImageRules.strict(GuideIcons.icon(owner(l)?.description(l, p.index)))
    }

    /** Ask for get_short_epg for a channel with no XMLTV data (two requests at a time, once per channel). */
    fun requestFallback(channel: Channel) {
        val c = creds ?: return
        val had = shortEpg[channel.streamId]
        // Not again for half an hour, whatever came back: a provider can keep sending programmes that are over.
        if (askedAt[channel.streamId]?.let { clock() - it in 0 until CHECK_MS } == true) return
        if (hasXmltv(channel) || had != null && (had.isEmpty() || had.any { it.stop > clock() / 1000 }) || !inflight.add(channel.streamId)) return
        askedAt[channel.streamId] = clock()
        scope.launch {
            val entries = fetchLimit.withPermit {
                withContext(Dispatchers.IO) {
                    val nowSec = System.currentTimeMillis() / 1000
                    val json = if (DemoMode.isDemo(c.server)) DemoMode.epgJson(channel.streamId, nowSec) else XtreamClient(c).shortEpgJson(channel.streamId)
                    Epg.parseShortEpg(json)
                }
            }
            shortEpg[channel.streamId] = entries
            inflight.remove(channel.streamId)
        }
    }
}

/**
 * 1.18 (review 1.18-b LOW D): one refresh at a time. Asked while one runs, it notes "again" and the running one
 * starts the next when it finishes; asked while none runs, it starts now. Pure so it can be tested.
 */
class RefreshGate {
    @Volatile private var again = false

    /** True: start a refresh now. False: one is running; it will run once more when it finishes. */
    fun ask(running: Boolean): Boolean { if (running) { again = true; return false }; return true }

    /** Call when a refresh ends. True: run once more (asked meanwhile). */
    fun finished(): Boolean = again.also { again = false }
}

/**
 * 1.49.2: the wait after a failed refresh: 1, 2, 4, 8, then 10 minutes, and an hour from the sixth in a row (a guide that's always cut off or too
 * big can be 100 MB each time). A clock set back never makes it longer than an hour. Plain Kotlin, tested in GuideKeepsUpTest.
 */
class GuideRetry {
    private var fails = 0
    private var until = 0L
    fun failed(now: Long) { fails++; until = now + if (fails > SOON) HOUR_MS else minOf(10 * 60_000L, 60_000L shl (fails - 1)) }
    fun ok() { fails = 0; until = 0 }
    fun waitMs(now: Long): Long = (until - now).takeIf { it in 1..HOUR_MS } ?: 0
    fun ready(now: Long) = waitMs(now) == 0L
    companion object { const val SOON = 5; const val HOUR_MS = 3600_000L }
}
