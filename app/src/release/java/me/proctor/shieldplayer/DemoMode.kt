package me.proctor.shieldplayer

import android.content.Context
import java.io.Writer

/** Release stub: demo mode does not exist in release builds. */
@Suppress("UNUSED_PARAMETER", "unused")
object DemoMode {
    val account = AccountInfo(1)
    fun isDemo(serverInput: String): Boolean = false
    fun liveRecorderSource(upstream: androidx.media3.datasource.DataSource.Factory, uri: android.net.Uri): androidx.media3.datasource.DataSource.Factory = upstream
    fun isStress(server: String): Boolean = false
    fun credentials(server: String = "", user: String = ""): Credentials = throw IllegalStateException("No demo mode in release")
    fun simulatedLoginError(user: String): Pair<ErrorKind, String?>? = null
    fun simulatedPlaybackError(streamId: String): Triple<Int?, Boolean, AccountCheck?>? = null
    fun loadWithProgress(ctx: Context, server: String, progress: (LoadProgress) -> Unit): LibraryData = throw IllegalStateException("No demo mode in release")
    fun vodUri(ctx: Context, creds: Credentials, itemId: String = ""): String? = null
    fun demoSubtitle(server: String): String? = null
    fun load(ctx: Context, server: String): LibraryData = throw IllegalStateException("No demo mode in release")
    fun writeXmltv(server: String, nowSec: Long, groups: List<CategoryGroup>, out: Writer): Boolean = false
    fun epgJson(streamId: String, nowSec: Long): String? = null
    @Volatile var extraEpisodes = 0
    fun seriesInfo(show: Show): SeriesInfo? = null
    fun movieInfo(movie: Movie): MovieInfo? = null
    fun demoCast(): List<Tmdb.Person> = emptyList()
    fun demoCredits(personId: String, movies: List<Movie>, shows: List<Show>): List<CastMatch.Credit>? = null
    fun seedResume(store: ResumeStore, data: LibraryData) {}
    fun streamUri(ctx: Context, creds: Credentials, streamId: String): String? = null
    /** Debug builds only: seeds a learned Home for previews. Release: nothing. */
    fun seedLearning(ctx: android.content.Context, store: me.proctor.shieldplayer.sync.RecordStore, profileId: String) {}
}
