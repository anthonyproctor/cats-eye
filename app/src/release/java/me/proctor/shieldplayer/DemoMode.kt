package me.proctor.shieldplayer

import android.content.Context
import me.proctor.shieldplayer.preview.Preview
import me.proctor.shieldplayer.preview.PreviewData
import java.io.Writer

/**
 * Release builds: the debug demo servers don't exist here (typing "demo" or "demo-public" does nothing special). The
 * only made-up catalog is the 1.37 preview, which [Preview.isPreview] honours only inside a preview process started
 * by the sign-in screen's "Look around first" button.
 */
@Suppress("UNUSED_PARAMETER", "unused")
object DemoMode {
    val account get() = Preview.account
    fun isDemo(serverInput: String): Boolean = Preview.isPreview(serverInput)
    fun credentials(server: String = "", user: String = ""): Credentials =
        if (Preview.isPreview(server)) Preview.credentials else throw IllegalStateException("Not a preview")
    fun rehearsedLoginError(user: String): Pair<ErrorKind, String?>? = null
    fun simulatedPlaybackError(streamId: String): Triple<Int?, Boolean, AccountCheck?>? = null
    fun simulatedStall(streamId: String): Pair<Long, Long>? = null
    fun startHooks(ctx: Context) = Unit
    fun loadWithProgress(ctx: Context, server: String, progress: (LoadProgress) -> Unit): LibraryData =
        if (Preview.isPreview(server)) PreviewData.load(progress) else throw IllegalStateException("Not a preview")
    fun vodUri(ctx: Context, creds: Credentials, itemId: String = ""): String? = if (Preview.isPreview(creds.server)) PreviewData.vodUri(ctx) else null
    fun demoSubtitle(server: String): String? = null
    fun load(ctx: Context, server: String): LibraryData =
        if (Preview.isPreview(server)) PreviewData.load { } else throw IllegalStateException("Not a preview")
    fun writeXmltv(server: String, nowSec: Long, groups: List<CategoryGroup>, out: Writer): Boolean =
        Preview.isPreview(server) && PreviewData.writeXmltv(nowSec, groups, out)
    fun epgJson(streamId: String, nowSec: Long): String? = null
    @Volatile var extraEpisodes = 0
    fun seriesInfo(show: Show): SeriesInfo? = if (Preview.active) PreviewData.seriesInfo(show) else null
    fun movieInfo(movie: Movie): MovieInfo? = if (Preview.active) PreviewData.movieInfo(movie) else null
    fun demoCast(): List<Tmdb.Person> = emptyList()
    fun demoCredits(personId: String, movies: List<Movie>, shows: List<Show>): List<CastMatch.Credit>? = null
    fun seedResume(store: ResumeStore, data: LibraryData) { if (Preview.active) PreviewData.seedResume(store, data) }
    fun streamUri(ctx: Context, creds: Credentials, streamId: String): String? = if (Preview.isPreview(creds.server)) PreviewData.streamUri(ctx) else null
    /** Debug builds only: seeds a learned Home for previews. Release: nothing. */
    fun seedLearning(ctx: android.content.Context, store: me.proctor.shieldplayer.sync.RecordStore, profileId: String) {}
}
