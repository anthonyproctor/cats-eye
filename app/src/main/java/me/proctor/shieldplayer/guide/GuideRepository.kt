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
    var status by mutableStateOf("")
        private set
    var stats by mutableStateOf<GuideStats?>(null)
        private set
    /** Short EPG fallback by stream id (empty list = asked, nothing there). */
    val shortEpg = mutableStateMapOf<String, List<EpgEntry>>()

    private var creds: Credentials? = null
    private var dir: File? = null
    private var groups: List<CategoryGroup> = emptyList()
    private var job: Job? = null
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
        inflight.clear()
        job?.cancel()
        job = scope.launch {
            val cached = withContext(Dispatchers.IO) { dir?.let { GuideCache.read(it) } }
            data = cached
            status = describe(cached)
            val ext = withContext(Dispatchers.IO) { dir?.let { File(it, "ext") }?.let { e -> GuideCache.read(e) to ExternalEpg.readMap(e) } }
            if (ext != null && ExternalEpg.url(ctx) != null) useExt(ext.first, ext.second.first, ext.second.second) else useExt(null, emptyMap(), emptyMap())
            if (GuideCache.isStale(cached, System.currentTimeMillis())) refreshNow()
        }
    }

    fun update() {
        if (updating) return
        job = scope.launch { refreshNow() }
    }

    fun stop() {
        job?.cancel()
        data = null
        useExt(null, emptyMap(), emptyMap())
        creds = null
        shortEpg.clear()
    }

    private fun describe(d: GuideData?): String = when {
        d == null -> "No guide yet"
        d.programmeCount == 0 -> "Your provider sent no guide data"
        else -> {
            val mins = (System.currentTimeMillis() - d.fetchedAt) / 60_000
            val ago = when { mins < 1 -> "just now"; mins < 60 -> "$mins min ago"; else -> "${mins / 60} h ago" }
            "Guide data for ${d.channels.size} channels, ${d.programmeCount} programmes, updated $ago"
        }
    }

    private suspend fun refreshNow() {
        val c = creds ?: return
        val d = dir ?: return
        updating = true
        status = "Updating guide…"
        val result = withContext(Dispatchers.IO) {
            val t0 = System.currentTimeMillis()
            val now = t0 / 1000
            val wanted = groups.flatMap { it.channels }.mapNotNull { EpgKey.of(it.epgId) }.toHashSet()
            d.mkdirs()
            // A new description file; the old pair stays readable until the new index replaces the old (threat M8).
            val descFile = GuideCache.descFile(d)
            try {
                val stats = Xmltv.Stats()
                val builder = FileOutputStream(descFile).buffered(64 * 1024).use { descOut ->
                    val b = GuideBuilder(wanted, now - 6 * 3600, now + 3 * 86400 + 3600, descOut)
                    if (DemoMode.isDemo(c.server)) {
                        val xml = File(d, "demo.xml")
                        BufferedWriter(xml.writer(), 64 * 1024).use { DemoMode.writeXmltv(c.server, now, groups, it) }
                        xml.reader().buffered(64 * 1024).use { Xmltv.parse(it, b, stats) }
                        xml.delete()
                    } else {
                        XtreamClient(c).openXmltv()?.use { Xmltv.parse(it, b, stats) }
                    }
                    b
                }
                // An empty, broken or cut-off download never replaces a good guide; an empty guide counts only as a
                // whole <tv>…</tv> (M2).
                if (!stats.usable(builder.kept)) throw java.io.IOException("no complete guide in the download")
                val g = builder.build(System.currentTimeMillis(), descFile)
                GuideCache.write(d, g)
                val bytes = GuideCache.idxFile(d).length() + descFile.length()
                Result.success(Triple(g, GuideStats(g.programmeCount, g.channels.size, System.currentTimeMillis() - t0, bytes, "xmltv"), builder.trimmed))
            } catch (e: Exception) {
                descFile.delete()
                Result.failure(e)
            }
        }
        result.onSuccess { (g, s, cut) ->
            data = g
            stats = s
            trimmed = cut
            status = describe(g) + if (cut) " (guide trimmed)" else ""
        }.onFailure {
            status = "Couldn't update the guide. Showing what's cached."
        }
        refreshExternal()
        updating = false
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
                    val b = GuideBuilder(m.wanted, now - 6 * 3600, now + 3 * 86400 + 3600, out)
                    Fetch.open(url, noPublicToPrivate = true)?.use { Xmltv.parse(it, b, st) { id, names, icon -> m.channel(id, names, icon) } }
                    b
                }
                if (!st.sawRoot || !st.sawEnd) throw java.io.IOException("not a complete XMLTV guide") // cut off: keep the last copy (M2)
                val g = b.build(System.currentTimeMillis(), descFile)
                ExternalEpg.writeMap(d, m)
                GuideCache.write(d, g)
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

    /** [max]: stop after this many (now and next need only the first few, not 12 hours of them). */
    fun programs(channel: Channel, from: Long, to: Long, max: Int = Int.MAX_VALUE): List<GuideProgram> {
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
        if (hasXmltv(channel) || channel.streamId in shortEpg || !inflight.add(channel.streamId)) return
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
