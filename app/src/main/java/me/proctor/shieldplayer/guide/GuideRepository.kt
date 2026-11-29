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
        creds = null
        shortEpg.clear()
    }

    private fun describe(d: GuideData?): String = when {
        d == null -> "No guide yet"
        d.programmeCount == 0 -> "Your provider sent no guide data"
        else -> {
            val mins = (System.currentTimeMillis() - d.fetchedAt) / 60_000
            val ago = when { mins < 1 -> "just now"; mins < 60 -> "$mins min ago"; else -> "${mins / 60} h ago" }
            "${d.channels.size} channels, ${d.programmeCount} programmes, updated $ago"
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
            val descTmp = File(d, "guide.desc.tmp")
            try {
                val builder = FileOutputStream(descTmp).buffered(64 * 1024).use { descOut ->
                    val b = GuideBuilder(wanted, now - 6 * 3600, now + 3 * 86400 + 3600, descOut)
                    if (DemoMode.isDemo(c.server)) {
                        val xml = File(d, "demo.xml")
                        BufferedWriter(xml.writer(), 64 * 1024).use { DemoMode.writeXmltv(c.server, now, groups, it) }
                        xml.reader().buffered(64 * 1024).use { Xmltv.parse(it, b) }
                        xml.delete()
                    } else {
                        XtreamClient(c).openXmltv()?.use { Xmltv.parse(it, b) }
                    }
                    b
                }
                val descFile = GuideCache.descFile(d)
                descFile.delete()
                descTmp.renameTo(descFile)
                val g = builder.build(System.currentTimeMillis(), descFile)
                GuideCache.write(d, g)
                val bytes = GuideCache.idxFile(d).length() + descFile.length()
                Result.success(g to GuideStats(g.programmeCount, g.channels.size, System.currentTimeMillis() - t0, bytes, "xmltv"))
            } catch (e: Exception) {
                descTmp.delete()
                Result.failure(e)
            }
        }
        updating = false
        result.onSuccess { (g, s) ->
            data = g
            stats = s
            status = describe(g)
        }.onFailure {
            status = "Couldn't update the guide. Showing what's cached."
        }
    }

    // ------------------------------------------------------------------ lookups

    fun programs(channel: Channel, from: Long, to: Long): List<GuideProgram> {
        val d = data
        val list = d?.list(channel.epgId)
        if (d != null && list != null && list.size > 0) {
            val out = ArrayList<GuideProgram>()
            var i = list.firstEndingAfter(from)
            while (i < list.size && list.starts[i] < to) {
                out += GuideProgram(list.starts[i], list.stops[i], d.title(list, i), list, i)
                i++
            }
            return out
        }
        return shortEpg[channel.streamId].orEmpty()
            .filter { it.stop > from && it.start < to }
            .map { GuideProgram(it.start, it.stop, it.title, null, -1) }
    }

    fun hasXmltv(channel: Channel) = data?.list(channel.epgId)?.let { it.size > 0 } == true

    fun nowNext(channel: Channel, nowSec: Long): NowNext? {
        val p = programs(channel, nowSec - 1, nowSec + 12 * 3600)
        val now = p.firstOrNull { it.isOn(nowSec) }
        val next = p.firstOrNull { it.start >= (now?.stop ?: nowSec) && it !== now }
        if (now == null && next == null) return null
        return NowNext(now?.let { EpgEntry(it.title, it.start, it.stop) }, next?.let { EpgEntry(it.title, it.start, it.stop) })
    }

    fun description(p: GuideProgram): String? {
        val l = p.list ?: return null
        return data?.description(l, p.index)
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
