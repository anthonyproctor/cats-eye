package me.proctor.shieldplayer

import android.content.ContentValues
import android.content.Context
import android.media.tv.TvContract
import android.os.Build
import java.net.URLDecoder
import java.net.URLEncoder

/**
 * 1.27 (owner 12/1: "Shield home screen integration"; 12/7: "yeah do the play next row"): Continue Watching on the
 * Android TV home screen's own Play Next row. Movies and episodes in progress, and the next episode after a finished
 * one (1.25.2 up-next), for the profile last used on this TV. Each entry opens Cats Eye straight into playback.
 *
 * - Pure part ([WatchNextPlan]): which entries, in which order, with which art and link. Tested on the JVM.
 * - Android part ([WatchNext]): writes this app's own rows in TvContract.WatchNextPrograms (no permission needed for
 *   an app's own rows, and no extra library), only what changed, off the main thread.
 * - Never shown: titles from adult sections, anything while the setting is off (each TV has its own switch), any
 *   profile with a PIN (its titles stay private).
 * - A row the viewer removed from Play Next stays removed until that title is watched again.
 */
object WatchNextPlan {
    const val MAX = 8

    data class Entry(
        val key: String, val movie: Boolean, val title: String, val season: Int?, val episode: Int?,
        val art: String?, val wide: Boolean, val positionMs: Long, val durationMs: Long, val engagedAt: Long,
        val next: Boolean, val uri: String,
    )

    /** What Play Next opens: a movie, or a show (its latest episode, or [episodeId] when nothing newer is known). */
    data class Target(val kind: Char, val id: String, val episodeId: String?, val profileId: String?)

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")
    private fun dec(s: String) = URLDecoder.decode(s, "UTF-8")

    fun uri(kind: Char, id: String, episodeId: String?, profileId: String): String =
        "catseye://play?k=$kind&id=${enc(id)}" + (episodeId?.let { "&ep=${enc(it)}" } ?: "") + "&p=${enc(profileId)}"

    /** Reads a link made by [uri]; null for anything else (unknown kind, missing or oversized fields). */
    fun parse(link: String?): Target? {
        if (link == null || link.length > 512 || !link.startsWith("catseye://play?")) return null
        val q = link.substringAfter('?').split('&').mapNotNull { kv -> kv.split('=', limit = 2).takeIf { it.size == 2 }?.let { it[0] to runCatching { dec(it[1]) }.getOrNull() } }.toMap()
        val k = q["k"]?.singleOrNull()?.takeIf { it == 'm' || it == 's' } ?: return null
        val id = q["id"]?.takeIf { it.isNotBlank() && it.length <= 64 } ?: return null
        return Target(k, id, q["ep"]?.takeIf { it.isNotBlank() && it.length <= 64 }, q["p"]?.takeIf { it.isNotBlank() && it.length <= 64 })
    }

    private val SE = Regex("""^S(\d{1,3}):E(\d{1,4})$""")

    /**
     * [points] is Continue Watching as the app has it (newest first, one per show). Movies and shows missing from the
     * catalog, and titles in adult sections, are left out.
     */
    fun plan(points: List<ResumePoint>, movie: (String) -> Movie?, show: (String) -> Show?, adult: (String) -> Boolean, profileId: String, max: Int = MAX): List<Entry> {
        val out = ArrayList<Entry>()
        for (p in points) {
            if (out.size >= max) break
            when (p.kind) {
                'm' -> {
                    val m = movie(p.id) ?: continue
                    if (adult(m.categoryId)) continue
                    out += Entry("m:${m.id}", true, m.title, null, null, m.poster?.takeIf { it.isNotBlank() }, false,
                        p.positionMs, p.durationMs, p.updatedAt, false, uri('m', m.id, null, profileId))
                }
                'e' -> {
                    val s = p.seriesId?.let(show) ?: continue
                    if (adult(s.categoryId)) continue
                    val se = p.label?.let { SE.find(it) }
                    val wide = s.backdrop?.takeIf { it.isNotBlank() }
                    out += Entry("s:${s.id}", false, s.title, se?.groupValues?.get(1)?.toInt(), se?.groupValues?.get(2)?.toInt(),
                        wide ?: s.cover?.takeIf { it.isNotBlank() }, wide != null, p.positionMs, p.durationMs, p.updatedAt, p.isUpNext,
                        uri('s', s.id, p.id, profileId))
                }
            }
        }
        return out
    }

    /** Rows to write: [existing] is key -> (row id, last engagement, still browsable). */
    data class Diff(val insert: List<Entry>, val update: List<Pair<Long, Entry>>, val delete: List<Long>)

    fun diff(want: List<Entry>, existing: Map<String, Triple<Long, Long, Boolean>>): Diff {
        val ins = ArrayList<Entry>(); val upd = ArrayList<Pair<Long, Entry>>(); val del = ArrayList<Long>()
        val wanted = want.associateBy { it.key }
        for ((k, row) in existing) {
            val e = wanted[k]
            when {
                e == null -> del += row.first
                // Removed by the viewer: left alone (and not re-added) until the title is watched again.
                !row.third && e.engagedAt <= row.second -> {}
                !row.third -> { del += row.first; ins += e }
                else -> upd += row.first to e
            }
        }
        for (e in want) if (e.key !in existing) ins += e
        return Diff(ins, upd, del)
    }
}

/** The Android side: this app's own Play Next rows. All calls belong off the main thread. */
object WatchNext {
    private val supported get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O

    fun sync(ctx: Context, want: List<WatchNextPlan.Entry>) {
        if (me.proctor.shieldplayer.preview.Preview.active) return // 1.37: the system's Play Next row is shared with the real app; preview never touches it
        if (!supported) return
        runCatching {
            val cr = ctx.contentResolver
            val existing = HashMap<String, Triple<Long, Long, Boolean>>()
            cr.query(TvContract.WatchNextPrograms.CONTENT_URI, arrayOf(TvContract.WatchNextPrograms._ID,
                TvContract.WatchNextPrograms.COLUMN_INTERNAL_PROVIDER_ID, TvContract.WatchNextPrograms.COLUMN_LAST_ENGAGEMENT_TIME_UTC_MILLIS,
                TvContract.WatchNextPrograms.COLUMN_BROWSABLE), null, null, null)?.use { c ->
                while (c.moveToNext()) {
                    val key = c.getString(1) ?: continue
                    existing[key] = Triple(c.getLong(0), c.getLong(2), c.getInt(3) != 0)
                }
            }
            val d = WatchNextPlan.diff(want, existing)
            for (id in d.delete) cr.delete(TvContract.buildWatchNextProgramUri(id), null, null)
            for ((id, e) in d.update) cr.update(TvContract.buildWatchNextProgramUri(id), values(e), null, null)
            for (e in d.insert) cr.insert(TvContract.WatchNextPrograms.CONTENT_URI, values(e))
        }.onFailure { ErrorLog.add("playnext", it.javaClass.simpleName) }
    }

    /** Removes every row (the setting was switched off, or nobody's signed in). */
    fun clear(ctx: Context) = sync(ctx, emptyList())

    private fun values(e: WatchNextPlan.Entry) = ContentValues().apply {
        put(TvContract.WatchNextPrograms.COLUMN_INTERNAL_PROVIDER_ID, e.key)
        put(TvContract.WatchNextPrograms.COLUMN_TYPE, if (e.movie) TvContract.PreviewPrograms.TYPE_MOVIE else TvContract.PreviewPrograms.TYPE_TV_EPISODE)
        put(TvContract.WatchNextPrograms.COLUMN_WATCH_NEXT_TYPE,
            if (e.next) TvContract.WatchNextPrograms.WATCH_NEXT_TYPE_NEXT else TvContract.WatchNextPrograms.WATCH_NEXT_TYPE_CONTINUE)
        put(TvContract.WatchNextPrograms.COLUMN_TITLE, e.title)
        e.season?.let { put(TvContract.WatchNextPrograms.COLUMN_SEASON_DISPLAY_NUMBER, it.toString()) }
        e.episode?.let { put(TvContract.WatchNextPrograms.COLUMN_EPISODE_DISPLAY_NUMBER, it.toString()) }
        e.art?.let {
            put(TvContract.WatchNextPrograms.COLUMN_POSTER_ART_URI, it)
            put(TvContract.WatchNextPrograms.COLUMN_POSTER_ART_ASPECT_RATIO,
                if (e.wide) TvContract.PreviewPrograms.ASPECT_RATIO_16_9 else TvContract.PreviewPrograms.ASPECT_RATIO_2_3)
        }
        if (e.durationMs > 0) {
            put(TvContract.WatchNextPrograms.COLUMN_LAST_PLAYBACK_POSITION_MILLIS, e.positionMs.coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
            put(TvContract.WatchNextPrograms.COLUMN_DURATION_MILLIS, e.durationMs.coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
        }
        put(TvContract.WatchNextPrograms.COLUMN_LAST_ENGAGEMENT_TIME_UTC_MILLIS, e.engagedAt)
        put(TvContract.WatchNextPrograms.COLUMN_INTENT_URI, e.uri)
        // BROWSABLE is the system's (it clears it when the viewer removes a row); apps don't write it.
    }
}
