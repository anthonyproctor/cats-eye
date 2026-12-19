package me.proctor.shieldplayer.preview

import android.content.Context
import me.proctor.shieldplayer.Credentials
import me.proctor.shieldplayer.Episode
import me.proctor.shieldplayer.LibraryData
import me.proctor.shieldplayer.LoadProgress
import me.proctor.shieldplayer.Movie
import me.proctor.shieldplayer.MovieInfo
import me.proctor.shieldplayer.R
import me.proctor.shieldplayer.ResumePoint
import me.proctor.shieldplayer.ResumeStore
import me.proctor.shieldplayer.SeriesInfo
import me.proctor.shieldplayer.Show
import me.proctor.shieldplayer.countsLine
import java.io.Writer
import kotlin.math.abs

/**
 * 1.37: what a preview sign-in loads and plays, in both build types (DemoMode hands the preview login here). Everything
 * is local: the made-up catalog, guide and scoreboard, and the two bundled clips.
 */
object PreviewData {
    fun load(progress: (LoadProgress) -> Unit): LibraryData {
        progress(LoadProgress("Opening the preview", 0.2f))
        val d = PreviewCatalog.data()
        PreviewScores.install() // the made-up games for the Game Companion, Sports Now and league cards
        progress(LoadProgress("Opening the preview", 0.96f, countsLine(d.live.sumOf { it.channels.size }, d.movies.size, d.shows.size)))
        return d
    }

    fun writeXmltv(nowSec: Long, groups: List<me.proctor.shieldplayer.CategoryGroup>, out: Writer): Boolean = PreviewCatalog.writeXmltv(nowSec, groups, out)

    fun movieInfo(m: Movie): MovieInfo? = PreviewCatalog.movieInfo(m)

    /** Made-up seasons and episodes (1 to 4 seasons, 6 to 10 episodes each), the same for a show every time. */
    fun seriesInfo(show: Show): SeriesInfo {
        val h = abs(show.id.hashCode())
        val seasons = (1..(1 + h % 4)).toList()
        val eps = seasons.associateWith { s ->
            (1..(6 + (h + s) % 5)).map { e -> Episode("${show.id}-s$s-e$e", s, e, "Episode $e", "mp4", (40 + (h + e) % 16) * 60, null, null) }
        }
        return SeriesInfo(seasons, eps, show.plot, show.backdrop)
    }

    /**
     * A few Continue Watching entries, so the preview's Home isn't empty. They live in the preview store only. Every
     * title plays the 3-minute clip, so the points sit inside it (a point past its end jumped straight to the next
     * episode, seen on the emulator).
     */
    fun seedResume(store: ResumeStore, data: LibraryData) {
        if (store.all().isNotEmpty()) return
        val now = System.currentTimeMillis()
        val picks = data.movies.filter { it.poster != null }.take(2)
        picks.getOrNull(0)?.let { store.save(ResumePoint('m', it.id, null, 70_000L, CLIP_MS, now - 1000)) }
        picks.getOrNull(1)?.let { store.save(ResumePoint('m', it.id, null, 115_000L, CLIP_MS, now - 5000)) }
        data.shows.filter { it.cover != null }.take(2).forEachIndexed { i, sh ->
            val info = seriesInfo(sh)
            val ep = info.episodes[info.seasons.last()]!!.firstOrNull() ?: return@forEachIndexed // the season's first: Resume plays on through the rest
            store.save(ResumePoint('e', ep.id, sh.id, 60_000L, CLIP_MS, now - 2000 - i, "S${ep.season}:E${ep.number}"))
        }
    }

    /** The bundled movie clip's length. */
    const val CLIP_MS = 180_000L

    /** Every live channel plays the bundled colour bars. */
    fun streamUri(ctx: Context): String = "android.resource://${ctx.packageName}/${R.raw.demo_ts}"

    /** Movies and episodes play the bundled 3 minute clip (two audio and two subtitle tracks). */
    fun vodUri(ctx: Context): String = "android.resource://${ctx.packageName}/${R.raw.demo_vod}"

    fun isPreview(c: Credentials?) = Preview.isPreview(c?.server)
}
