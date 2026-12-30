package me.proctor.shieldplayer.ui

import android.view.ViewGroup
import androidx.activity.compose.BackHandler
import androidx.annotation.OptIn
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import me.proctor.shieldplayer.AppState
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import me.proctor.shieldplayer.XtreamClient
import me.proctor.shieldplayer.TrackPrefs
import me.proctor.shieldplayer.Catchup
import me.proctor.shieldplayer.DemoMode
import me.proctor.shieldplayer.Friendly
import me.proctor.shieldplayer.ResumePoint
import me.proctor.shieldplayer.Screen
import me.proctor.shieldplayer.Vod
import me.proctor.shieldplayer.VodItem

private const val NEXT_COUNTDOWN_S = 10   // when the card shows: me.proctor.shieldplayer.NextCard (credits chapter, learned, 25 s)

/** Chapter markers the file carries (Matroska chapters reach Media3 as track metadata). Hidden ones are skipped. */
@OptIn(UnstableApi::class)
private fun chaptersOf(tracks: Tracks): List<me.proctor.shieldplayer.ChapterMark> {
    val out = ArrayList<me.proctor.shieldplayer.ChapterMark>()
    for (g in tracks.groups) for (k in 0 until g.length) {
        val md = g.getTrackFormat(k).metadata ?: continue
        for (i in 0 until md.length()) {
            val e = md.get(i) as? androidx.media3.extractor.metadata.Chapter ?: continue
            if (e.isHidden) continue
            val end = e.endTimeMs.takeIf { it != C.TIME_UNSET && it > e.startTimeMs } ?: -1L
            out += me.proctor.shieldplayer.ChapterMark(e.startTimeMs, end, e.title?.value.orEmpty())
        }
    }
    return out.distinctBy { it.startMs to it.title }
}

/**
 * Movies and episodes. Key map (docs/design/spec.md): OK play/pause; Left/Right skip 10 s (held: 30 s, then
 * 60 s steps) on a scrub bar that seeks when you let go; Hold OK, Down or Menu: audio and subtitles;
 * Up: show the bar; Back: exit (position saved).
 */
@OptIn(UnstableApi::class)
@Composable
fun VodPlayerScreen(state: AppState, s: Screen.VodPlayer) {
    val t = theme
    val ctx = LocalContext.current
    val creds = state.creds ?: return
    val scope = rememberCoroutineScope()
    var item by remember { mutableStateOf(s.item) }
    // 1.18 (living room): until the first picture, the title's art stays up under the spinner, never plain black.
    var firstFrame by remember { mutableStateOf(false) }
    var startMs by remember { mutableLongStateOf(s.startMs) }
    val vodBudget = remember { me.proctor.shieldplayer.RecoveryBudget() }
    val refusals = remember { me.proctor.shieldplayer.RecoveryBudget(maxTries = me.proctor.shieldplayer.ShortRefusal.WAITS_MS.size) } // 1.49.1
    var reconnecting by remember { mutableStateOf(false) }
    val checkingLogin by state.sync.awayChecking.collectAsState()
    LaunchedEffect(itemKeyOf(item)) { firstFrame = false; reconnecting = false }
    var position by remember { mutableLongStateOf(0L) }
    var duration by remember { mutableLongStateOf(0L) }
    var playing by remember { mutableStateOf(true) }
    /** 1.28.1: the picture is really moving (not just asked to play while it loads). */
    var reallyPlaying by remember { mutableStateOf(false) }
    var buffering by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<Pair<Friendly, String>?>(null) }
    var overlayToken by remember { mutableIntStateOf(0) }
    var overlay by remember { mutableStateOf(true) }
    var scrubTarget by remember { mutableStateOf<Long?>(null) }
    var scrubToken by remember { mutableIntStateOf(0) }
    // 1.20 (ScrubRules): a held Left or Right never seeks until it's let go; repeats move the thumb at most every 150 ms.
    var scrubHeld by remember { mutableStateOf(false) }
    var lastScrubMoveAt by remember { mutableLongStateOf(0L) }
    var lastScrubKeyAt by remember { mutableLongStateOf(0L) } // review 1.20 V1: any Left/Right event, for the lost key-up check
    var scrubMovedThisHold by remember { mutableLongStateOf(0L) } // review 1.20 V3: the per-hold cap
    var picker by remember { mutableStateOf(false) }
    var tracksVersion by remember { mutableIntStateOf(0) }
    val okHold = remember { me.proctor.shieldplayer.OkHold() } // 1.19.1: Hold OK by repeat, flag or time
    var nextCancelledFor by remember { mutableStateOf<String?>(null) }
    var retryToken by remember { mutableIntStateOf(0) }
    val focus = remember { FocusRequester() }
    // Episode controls under the scrub bar (series only): Previous, Next, Episodes. Down from the scrub bar.
    var episodeRow by remember { mutableStateOf(false) }
    // Item 6 (1.13 QA): the row is left only when its focus really goes, never on the first "no focus yet" callback.
    var rowHadFocus by remember { mutableStateOf(false) }
    var rowHasFocus by remember { mutableStateOf(false) }
    // Review 1.20 V2: the episode row's buttons, moved between by hand (VodKeys.rowMove), and the cast row by real focus.
    val rowReqs = remember { List(3) { FocusRequester() } } // Previous, Next, Episodes (only the shown ones are used)
    var rowIndex by remember { mutableIntStateOf(0) }
    var castHasFocus by remember { mutableStateOf(false) }
    var boxFocused by remember { mutableStateOf(false) }
    // Review 1.20 B B1: Previous episode from E2 or Next onto the last episode removes the focused button with it.
    var refocusRow by remember { mutableIntStateOf(0) }
    var episodesPanel by remember { mutableStateOf(false) }
    val rowFirst = remember { FocusRequester() }
    val trayAnim = androidx.compose.animation.core.animateFloatAsState(if (episodesPanel) 1f else 0f, androidx.compose.animation.core.tween(240), label = "tray")
    // 1.10: chapter markers (Skip Intro, Credits), the per-show next-card learner, and the cast on pause.
    var marks by remember { mutableStateOf<List<me.proctor.shieldplayer.ChapterMark>>(emptyList()) }
    val learner = remember { me.proctor.shieldplayer.NextCardLearner.forContext(ctx) }
    // 1.28: Skip Intro learned from the viewer's own skips (see IntroLearn).
    val introLearner = remember { me.proctor.shieldplayer.IntroLearner.forContext(ctx) }
    var introTick by remember { mutableIntStateOf(0) }
    var scrubFrom by remember { mutableStateOf<Long?>(null) }
    var lastJump by remember { mutableStateOf<Pair<Long, Long>?>(null) }
    var learnedSkipAt by remember { mutableStateOf<Long?>(null) }
    var jumpEvent by remember { mutableStateOf<Pair<Long, Long>?>(null) }
    var pauseCast by remember { mutableStateOf<List<me.proctor.shieldplayer.Tmdb.Person>?>(null) }
    var castFocus by remember { mutableStateOf(false) }
    var person by remember { mutableStateOf<me.proctor.shieldplayer.Tmdb.Person?>(null) }
    val castFirst = remember { FocusRequester() }


    val delayProc = remember { me.proctor.shieldplayer.DelayAudioProcessor().apply { delayMs = me.proctor.shieldplayer.PictureSound.delay(ctx) } }
    var audioDelay by remember { mutableIntStateOf(delayProc.delayMs) }
    // 1.16.2 (M1): the provider connection opens only through the slot taken with the login (StreamGate.kt).
    val slotRef = remember { java.util.concurrent.atomic.AtomicReference<me.proctor.shieldplayer.StreamSlot?>(null) }
    val source = remember {
        val http = DefaultHttpDataSource.Factory().setAllowCrossProtocolRedirects(true).setConnectTimeoutMs(15_000).setReadTimeoutMs(30_000)
        // 1.34.2: a re-open (seek, Cues at the end of an MKV, reconnect) the provider refuses for a moment is retried quietly.
        me.proctor.shieldplayer.QuietReopenDataSource.Factory(me.proctor.shieldplayer.GatedDataSource.Factory(DefaultDataSource.Factory(ctx, http), { slotRef.get() })) { item !is VodItem.Replay }
    }
    val player = remember {
        ExoPlayer.Builder(ctx, me.proctor.shieldplayer.renderersWithDelay(ctx, delayProc).apply { setEnableDecoderFallback(true) }).setTrackSelector(me.proctor.shieldplayer.catsEyeTrackSelector(ctx)).setMediaSourceFactory(DefaultMediaSourceFactory(ctx).setDataSourceFactory(source)).build()
            .apply { playWhenReady = true; applyTrackDefaults(this, ctx) }
    }
    val rateMatch = rememberRateMatch(state, player) // 1.15: frame rate matching
    val gateSwallowed = remember { HashSet<Long>() } // review 1.22 B-N9: key-downs the start gate swallowed
    var resumeNote by remember { mutableStateOf<String?>(null) }
    ProblemLogHook(player, problemTitle(item), live = item is VodItem.Replay) // 1.22: the problem log
    LaunchedEffect(resumeNote) { if (resumeNote != null) { kotlinx.coroutines.delay(5_000); resumeNote = null } }

    fun title(i: VodItem) = when (i) { is VodItem.Film -> i.movie.title; is VodItem.Ep -> i.show.title; is VodItem.Replay -> i.title }
    @Composable fun subtitle(i: VodItem) = when (i) {
        is VodItem.Film -> i.movie.year?.toString()
        is VodItem.Ep -> i.episodes[i.index].let { "S${it.season}:E${it.number}  ${it.title}" }
        is VodItem.Replay -> "\u21BA Replay  \u00B7  ${i.channel.name}  \u00B7  ${formatTime(i.start)} \u2013 ${formatTime(i.stop)}"
    }
    fun itemKey(i: VodItem) = when (i) { is VodItem.Film -> i.movie.id; is VodItem.Ep -> i.episodes[i.index].id; is VodItem.Replay -> i.channel.streamId }
    var queryFormTried by remember { mutableStateOf(false) }
    val next = (item as? VodItem.Ep)?.let { e -> e.episodes.getOrNull(e.index + 1) }

    fun save() {
        val pos = if (rateMatch.gated) rateMatch.startPos else player.currentPosition
        val dur = player.duration.takeIf { it != C.TIME_UNSET && it > 0 } ?: return
        val now = state.sync.store.now()
        when (val i = item) {
            is VodItem.Film -> state.saveResume(ResumePoint('m', i.movie.id, null, pos, dur, now))
            is VodItem.Ep -> i.episodes[i.index].let { e ->
                val p = ResumePoint('e', e.id, i.show.id, pos, dur, now, "S${e.season}:E${e.number}")
                state.saveResume(p)
                // 1.25.2: a finished episode isn't a finished show. With a next episode, the show stays on Continue
                // Watching at it (from the start); after the last one it leaves.
                if (p.progress >= me.proctor.shieldplayer.ResumeStore.DONE) next?.let { n ->
                    if (state.resumeFor('e', n.id)?.takeIf { !it.isUpNext } == null)
                        state.saveResume(ResumePoint.upNext(n.id, i.show.id, "S${n.season}:E${n.number}", now + 1))
                }
            }
            is VodItem.Replay -> {} // catch-up isn't part of Continue Watching
        }
    }

    var pictureMode by remember(item) { mutableIntStateOf(me.proctor.shieldplayer.PictureSound.mode(ctx, "vod:" + itemKey(item))) }
    var playCreds by remember { mutableStateOf<me.proctor.shieldplayer.Credentials?>(null) }
    var leaseId by remember { mutableStateOf<String?>(null) }
    DisposableEffect(Unit) { onDispose { slotRef.getAndSet(null)?.release(); state.sync.release(leaseId) } }

    // ---------------------------------------------------------------- subtitles
    val subSettings = remember { me.proctor.shieldplayer.subs.SubtitleSettings(ctx) }
    val fetcher = remember { me.proctor.shieldplayer.subs.SubtitleFetcher(ctx, subSettings) }
    val subStyle = remember { subSettings.style }
    var currentUri by remember { mutableStateOf<String?>(null) }
    // Memory is per movie, or per show for episodes. Catch-up replays have none.
    val memKey = when (val i = item) {
        is VodItem.Film -> me.proctor.shieldplayer.subs.SubtitleMemoryStore.titleKey('m', i.movie.id)
        is VodItem.Ep -> me.proctor.shieldplayer.subs.SubtitleMemoryStore.titleKey('s', i.show.id)
        is VodItem.Replay -> null
    }
    val cacheKind = if (item is VodItem.Ep) 'e' else 'm'
    var onlineResults by remember(item) { mutableStateOf<List<me.proctor.shieldplayer.subs.SubResult>>(emptyList()) }
    var onlineStatus by remember(item) { mutableStateOf<String?>(null) }
    var onlineFile by remember(item) { mutableStateOf<java.io.File?>(null) }
    var onlineFileId by remember(item) { mutableStateOf<Long?>(null) }
    var onlineLang by remember(item) { mutableStateOf<String?>(null) }
    var offsetMs by remember(item) { mutableLongStateOf(memKey?.let { subSettings.memory.get(it)?.offsetMs } ?: 0L) }
    var syncToken by remember(item) { mutableIntStateOf(0) }
    var decided by remember(item) { mutableStateOf(false) }
    var fetching by remember(item) { mutableStateOf(false) }
    // Owner bug (1.17): "Find online subtitles" kept the menu open: the search runs in place, Back cancels it.
    var searching by remember(item) { mutableStateOf(false) }
    var searchLang by remember(item) { mutableStateOf<String?>(null) }
    var searchJob by remember(item) { mutableStateOf<kotlinx.coroutines.Job?>(null) }

    fun mediaItemFor(uri: String): MediaItem {
        val b = MediaItem.Builder().setUri(uri)
        val f = onlineFile
        if (f != null) b.setSubtitleConfigurations(listOf(
            MediaItem.SubtitleConfiguration.Builder(android.net.Uri.fromFile(fetcher.shifted(f, offsetMs)))
                .setMimeType(androidx.media3.common.MimeTypes.APPLICATION_SUBRIP)
                .setLanguage(onlineLang).setLabel("Online").setId("online")
                .setSelectionFlags(C.SELECTION_FLAG_DEFAULT).build()))
        return b.build()
    }

    /** Swap in (or re-time) the online file without losing the place. */
    fun sideload() {
        val uri = currentUri ?: return
        val pos = player.currentPosition
        player.setMediaItem(mediaItemFor(uri), pos)
        player.prepare()
        onlineLang?.let { subtitlesOn(player, it) }
    }

    fun itemCacheId() = when (val i = item) { is VodItem.Film -> i.movie.id; is VodItem.Ep -> i.episodes[i.index].id; is VodItem.Replay -> "" }
    fun pointerKey(lang: String) = "subptr_${cacheKind}_${itemCacheId()}_$lang"

    suspend fun query(lang: String): me.proctor.shieldplayer.subs.SubQuery = withContext(Dispatchers.IO) {
        val demo = DemoMode.isDemo(creds.server)
        val hash = if (demo) null else currentUri?.let { me.proctor.shieldplayer.subs.SubtitleFetcher.remoteHash(it) }
        when (val i = item) {
            is VodItem.Film -> {
                val info = if (demo) DemoMode.movieInfo(i.movie) else runCatching { XtreamClient(creds).movieInfo(i.movie.id) }.getOrNull()
                me.proctor.shieldplayer.subs.SubQuery(lang, info?.tmdbId, info?.imdbId, i.movie.title, i.movie.year, movieHash = hash)
            }
            is VodItem.Ep -> {
                val e = i.episodes[i.index]
                val info = if (demo) DemoMode.seriesInfo(i.show) else runCatching { XtreamClient(creds).seriesInfo(i.show.id) }.getOrNull()
                me.proctor.shieldplayer.subs.SubQuery(lang, info?.tmdbId, info?.imdbId, i.show.title, season = e.season, episode = e.number, movieHash = hash)
            }
            is VodItem.Replay -> me.proctor.shieldplayer.subs.SubQuery(lang, title = i.title)
        }
    }

    fun langName(l: String) = TrackPrefs.label(l, null, 0, 0)

    /** Hold OK > Find online subtitles (1.17): search only, results listed in the open menu. */
    suspend fun searchOnline(lang: String) {
        if (!subSettings.hasKey) { onlineStatus = "Add an OpenSubtitles API key in Settings > Subtitles to find subtitles online."; return }
        searching = true; searchLang = lang; onlineStatus = null; onlineResults = emptyList()
        try {
            val found = try { withContext(Dispatchers.IO) { fetcher.search(query(lang)) }.take(5) } catch (p: me.proctor.shieldplayer.subs.SubtitleProblem) { onlineStatus = p.message; return }
            onlineResults = found
            if (found.isEmpty()) onlineStatus = OnlineSubsFlow.noneFound(langName(lang))
        } finally { searching = false }
    }

    /** Search (once per title), then download [chosen] or the best result, cache it, and sideload it. */
    suspend fun fetchOnline(lang: String, chosen: me.proctor.shieldplayer.subs.SubResult? = null) {
        if (fetching) return
        if (!subSettings.hasKey) { onlineStatus = "Add an OpenSubtitles API key in Settings > Subtitles to find subtitles online."; return }
        fetching = true
        try {
            if (onlineResults.isEmpty()) {
                onlineStatus = "Searching OpenSubtitles\u2026"
                val q = query(lang)
                onlineResults = try { withContext(Dispatchers.IO) { fetcher.search(q) }.take(5) } catch (p: me.proctor.shieldplayer.subs.SubtitleProblem) { onlineStatus = p.message; return }
                if (onlineResults.isEmpty()) { onlineStatus = "No ${langName(lang)} subtitles found online."; return }
            }
            val r = chosen ?: onlineResults.first()
            val name = me.proctor.shieldplayer.subs.SubtitleMemoryStore.cacheName(cacheKind, itemCacheId(), lang, r.fileId)
            onlineStatus = if (fetcher.cached(name) != null) null else "Downloading\u2026"
            val file = try {
                withContext(Dispatchers.IO) { fetcher.download(r, name) }
            } catch (p: me.proctor.shieldplayer.subs.SubtitleProblem) {
                val demo = if (p.needsSettings) DemoMode.demoSubtitle(creds.server) else null
                if (demo == null) { onlineStatus = p.message; return }
                onlineStatus = "Demo file: OpenSubtitles needs a login to download, so this demo uses made-up lines."
                withContext(Dispatchers.IO) { fetcher.save(name, demo) }
            }
            subSettings.kv.put(pointerKey(lang), r.fileId.toString())
            onlineFile = file; onlineFileId = r.fileId; onlineLang = lang
            if (onlineStatus == null || onlineStatus == "Downloading\u2026") onlineStatus = "Using: ${r.release.ifBlank { "file ${r.fileId}" }}"
            sideload()
            memKey?.let { k -> subSettings.memory.update(k, me.proctor.shieldplayer.subs.SubMemory(true, lang, r.fileId, offsetMs)) { it.copy(on = true, language = lang, fileId = r.fileId) } }
            state.showToast(OnlineSubsFlow.loadedToast(langName(lang)))
        } finally { fetching = false }
    }

    // 1.21 codec check: no decoder here for any of the video: stop and say so, not a black screen. Review 1.21 B1:
    // a track that only exceeds what the decoder declares still plays (the decoder-error path decides that one).
    LaunchedEffect(tracksVersion) {
        val f = videoProblem(player, allowExceeds = true, live = false) ?: return@LaunchedEffect
        if (error != null) return@LaunchedEffect
        android.util.Log.w("CatsEye", "Video format not supported: " + f.body.substringAfter("It's ").substringBefore(","))
        me.proctor.shieldplayer.ErrorLog.add("vod", "VIDEO_UNSUPPORTED")
        player.stop(); buffering = false
        error = f to "VIDEO_UNSUPPORTED"; overlayToken++
    }
    // Living room #6: say so when none of the audio can play here, instead of playing silent (once per format).
    var audioWarned by remember { mutableStateOf<String?>(null) }
    // 1.29: the message comes with "Open in another player" beside it (AudioProblemCard), not as a toast.
    var audioCard by remember { mutableStateOf<String?>(null) }
    var audioCardClosed by remember { mutableIntStateOf(0) } // focus goes back to the player when the card closes
    // 1.19.1: only once the audio capabilities have settled (an HDMI re-sync reports none for a moment); new tracks
    // (the re-selection when they come back) cancel the wait.
    // Review 1.19.1 LOW 8: the wait restarts only when the problem itself changes, not on every track change.
    val audioNow = remember(tracksVersion) { audioProblem(player) }
    LaunchedEffect(audioNow) {
        audioNow ?: return@LaunchedEffect
        kotlinx.coroutines.delay(me.proctor.shieldplayer.AUDIO_SETTLE_MS)
        // 1.22.1: while the audio watchdog is re-selecting or putting the TV back, the message waits for it.
        var w = 0
        while (rateMatch.audioRepairing && w < 15_000) { kotlinx.coroutines.delay(250); w += 250 }
        val msg = audioProblem(player) ?: return@LaunchedEffect
        if (msg != audioWarned) { audioWarned = msg; android.util.Log.w("CatsEye", msg); audioCard = msg; me.proctor.shieldplayer.ProblemLog.add(me.proctor.shieldplayer.ProblemLog.Kind.AUDIO, msg) }
    }
    LaunchedEffect(audioNow) { if (audioNow == null) audioCard = null } // a re-selection found playable audio
    /**
     * 1.29: hands the stream the player already has to another app (ExternalPlayer). The place is saved and the player
     * closed first, so the account's one connection is free for the other app.
     */
    fun openElsewhere() {
        val uri = player.currentMediaItem?.localConfiguration?.uri?.toString()
        val name = when (val i = item) {
            is VodItem.Ep -> i.episodes[i.index].let { "${i.show.title} S${it.season}:E${it.number}" }
            else -> title(i)
        }
        me.proctor.shieldplayer.ExternalPlayer.open(ctx, uri, name) { save(); state.screen = s.returnTo }?.let { state.showToast(it) }
    }
    // 1.48: a picture this TV can't decode: OK hands it to another player, when the TV has one.
    val videoBad = me.proctor.shieldplayer.VideoSupport.isUnsupported(error?.first)
    val elsewhere = remember(videoBad, error) { videoBad && me.proctor.shieldplayer.ExternalPlayer.takers(ctx, player.currentMediaItem?.localConfiguration?.uri?.toString()) }
    // First tracks of each title: decide on/off and language, then use an embedded track, the cache, or fetch.
    // Review 1.22 A-B1: never while the start gate has the audio off (no audio track is selected yet, so the audio's
    // language would read as unknown and the default mode would leave a French title's subtitles off). The gate turning
    // the audio back on changes the tracks, and the decision runs then, against the real audio track.
    LaunchedEffect(tracksVersion, rateMatch.gated) {
        if (!SubtitleStart.mayDecide(decided, memKey != null, rateMatch.gated) || memKey == null) return@LaunchedEffect
        val groups = player.currentTracks.groups
        if (groups.none { it.type == C.TRACK_TYPE_AUDIO || it.type == C.TRACK_TYPE_VIDEO }) return@LaunchedEffect
        // Garage pass (review 1.22 A-B1): right after the gate the audio is being selected again; wait for it (a later
        // track change runs this again) unless none of the audio can play here, which is decided as before.
        if (!SubtitleStart.audioSettled(groups.filter { it.type == C.TRACK_TYPE_AUDIO }.map { g -> g.isSelected to (0 until g.length).any { g.isTrackSupported(it) } })) return@LaunchedEffect
        decided = true
        var audioLang: String? = null
        for (g in groups) if (g.type == C.TRACK_TYPE_AUDIO) for (k in 0 until g.length) if (g.isTrackSelected(k)) audioLang = g.getTrackFormat(k).language
        val mem = subSettings.memory.get(memKey)
        val d = me.proctor.shieldplayer.subs.SmartDefaults.decide(subSettings.mode, audioLang, subSettings.preferred, mem)
        if (!d.on) { subtitlesOffKeepForced(player); return@LaunchedEffect }
        val embedded = groups.any { g -> g.type == C.TRACK_TYPE_TEXT && (0 until g.length).any { TrackPrefs.normalize(g.getTrackFormat(it).language) == d.language } }
        if (embedded) { subtitlesOn(player, d.language); return@LaunchedEffect }
        // Already downloaded for this title and language: no network at all.
        val ptr = subSettings.kv.get(pointerKey(d.language))?.toLongOrNull()
        val cachedFile = ptr?.let { fetcher.cached(me.proctor.shieldplayer.subs.SubtitleMemoryStore.cacheName(cacheKind, itemCacheId(), d.language, it)) }
        if (cachedFile != null) {
            onlineFile = cachedFile; onlineFileId = ptr; onlineLang = d.language
            sideload()
            return@LaunchedEffect
        }
        // On the screen's scope: a later track change (the gate's audio coming back) must not cancel the search.
        if (subSettings.autoFetch) scope.launch { fetchOnline(d.language) }
        else onlineStatus = "No ${langName(d.language)} subtitles in this file. Find them online here."
    }

    // Sync nudge: re-time the online file a moment after the last press (one reload, not one per press).
    LaunchedEffect(syncToken) {
        if (syncToken == 0 || onlineFile == null) return@LaunchedEffect
        delay(700)
        sideload()
    }

    fun nudge(deltaMs: Long?) {
        offsetMs = if (deltaMs == null) 0 else (offsetMs + deltaMs).coerceIn(-60_000, 60_000)
        memKey?.let { k -> subSettings.memory.update(k, me.proctor.shieldplayer.subs.SubMemory(true, onlineLang, onlineFileId, 0)) { it.copy(offsetMs = offsetMs) } }
        syncToken++
    }

    fun playNext(): Boolean {
        val i = item as? VodItem.Ep ?: return false
        if (i.index + 1 >= i.episodes.size) return false
        save()
        item = i.copy(index = i.index + 1)
        startMs = 0
        return true
    }

    fun playPrevious(): Boolean {
        val i = item as? VodItem.Ep ?: return false
        if (i.index <= 0) return false
        save()
        item = i.copy(index = i.index - 1)
        startMs = 0
        return true
    }

    fun playEpisode(show: me.proctor.shieldplayer.Show, eps: List<me.proctor.shieldplayer.Episode>, idx: Int) {
        save()
        val e = eps[idx]
        state.playedEpisode(show, e.season, e.number)
        item = VodItem.Ep(show, eps, idx)
        startMs = state.resumeFor('e', e.id)?.positionMs ?: 0
    }

    /** 1.49.2: OK on the error card. Whatever the server has for this address now is what plays: the provider may have changed the file. */
    fun tryAgain() {
        currentUri?.let { source.takeAnyLength(android.net.Uri.parse(it)) }
        if (error?.first?.retry == me.proctor.shieldplayer.sync.AwayWords.ANYWAY) state.sync.playAnyway()
        startMs = player.currentPosition; retryToken++
    }

    DisposableEffect(Unit) {
        val l = object : Player.Listener {
            /** The same file again on a fresh connection, [wait] ms from now: prepare() keeps the place, the tracks, the subtitles and play or pause. */
            private fun again(wait: Long, at: Long) {
                val of = itemKey(item)
                reconnecting = true
                scope.launch {
                    delay(wait)
                    // Another title, something else that started it again, or no login held (off screen, moved to another TV).
                    if (itemKey(item) != of || player.playbackState != Player.STATE_IDLE) return@launch
                    if (slotRef.get() == null || error != null) { reconnecting = false; return@launch }
                    if (rateMatch.gated) { startMs = at; retryToken++ } else player.prepare()
                }
            }
            private fun ended() {
                save()
                if (state.sleepAtEpisodeEnd) { state.goToSleep(); return }
                if (nextCancelledFor == itemKey(item) || !playNext()) state.screen = s.returnTo
            }
            override fun onPlaybackStateChanged(st: Int) {
                buffering = st == Player.STATE_BUFFERING
                if (st == Player.STATE_READY) { reconnecting = false; vodBudget.ready(System.currentTimeMillis()); refusals.ready(System.currentTimeMillis()); me.proctor.shieldplayer.LimitGrace.shared.streamOpen(System.currentTimeMillis()) } else { vodBudget.unhealthy(); refusals.unhealthy() }
                if (st == Player.STATE_ENDED) ended()
            }
            override fun onIsPlayingChanged(isPlaying: Boolean) { reallyPlaying = isPlaying; playing = isPlaying || player.playWhenReady; if (!isPlaying) save(); state.sync.cloudPace.paused(!isPlaying) }
            override fun onRenderedFirstFrame() { firstFrame = true }
            override fun onTracksChanged(tracks: Tracks) { tracksVersion++; chaptersOf(tracks).takeIf { it.isNotEmpty() }?.let { marks = it } }
            override fun onPlayerError(e: PlaybackException) {
                val r = item as? VodItem.Replay
                if (r != null && !queryFormTried && DemoMode.vodUri(ctx, creds, itemKey(item)) == null) {
                    // Panels differ: if the path form fails, try the query form once.
                    queryFormTried = true
                    player.setMediaItem(MediaItem.fromUri(Catchup.queryUrl(playCreds ?: creds, r.channel.streamId, r.start, r.stop, state.serverZone)), player.currentPosition)
                    player.prepare()
                    return
                }
                // 1.21 codec check: no decoder here for this video; say so instead of retrying a black screen.
                if (me.proctor.shieldplayer.VideoSupport.isDecoderError(e.errorCode)) videoProblem(player, allowExceeds = false, live = false)?.let { f ->
                    me.proctor.shieldplayer.ErrorLog.add("vod", e.errorCodeName)
                    buffering = false; error = f to e.errorCodeName; overlayToken++; return
                }
                val at = if (rateMatch.gated) rateMatch.startPos else player.currentPosition
                // A network blip: reconnect by itself at the same position, a few times, before showing the error.
                if (recoverable(e) && vodBudget.canTry()) {
                    me.proctor.shieldplayer.ErrorLog.add("vod", e.errorCodeName)
                    again(vodBudget.use(), at)
                    return
                }
                // 1.49.1: the server refused this part of the file, or had trouble of its own.
                if (me.proctor.shieldplayer.ShortRefusal.isEnd(e, at, player.duration)) { ended(); return }
                if (me.proctor.shieldplayer.ShortRefusal.isOne(e, firstFrame) && refusals.canTry()) {
                    val wait = me.proctor.shieldplayer.ShortRefusal.WAITS_MS[refusals.tries]
                    refusals.use()
                    me.proctor.shieldplayer.ErrorLog.add("vod", e.errorCodeName)
                    me.proctor.shieldplayer.ProblemLog.add(me.proctor.shieldplayer.ProblemLog.Kind.PLAYER, me.proctor.shieldplayer.Errors.playbackLog(e.errorCodeName,
                        me.proctor.shieldplayer.QuietReopenDataSource.statusOf(e), false, null, me.proctor.shieldplayer.RangeRefused.of(e)?.words()) + " (trying again, ${refusals.tries} of ${me.proctor.shieldplayer.ShortRefusal.WAITS_MS.size})")
                    again(wait, at)
                    return
                }
                buffering = false
                // 1.34.2: right after our own stream dropped, "Reconnecting…" and a quiet re-check before blaming another device.
                val wasOpen = firstFrame; val was = itemKey(item)
                scope.launch {
                    val f = explainPlayback(state, e, was, wasOpen) { reconnecting = it }
                    if (itemKey(item) != was) return@launch // moved to another title meanwhile
                    if (f == null) { startMs = player.currentPosition; retryToken++ } else { error = f to e.errorCodeName; overlayToken++ }
                }
            }
        }
        player.addListener(l)
        // 1.22 item 7c: stop now, release after the next screen has drawn (release blocks the main thread).
        onDispose { save(); player.removeListener(l); releaseAfterFrame(player, "movie or show") }
    }

    // 1.17 volume leveling (Settings > Audio), as for live TV.
    val leveler = remember { me.proctor.shieldplayer.AudioLeveler(ctx, player, me.proctor.shieldplayer.AudioLevel.plan(
        me.proctor.shieldplayer.AudioLevel.leveling(ctx), me.proctor.shieldplayer.AudioLevel.boost(ctx), 0)) }
    DisposableEffect(Unit) { onDispose { leveler.release() } }
    // 1.17 (N2, since 1.13): off screen nothing plays and the login goes back, as in the live player. ON_STOP saves
    // the place, stops the player, then gives back the slot and the lease; ON_START takes a lease again and resumes.
    val guard = remember { me.proctor.shieldplayer.LiveTuneGuard() }
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val obs = androidx.lifecycle.LifecycleEventObserver { _, e ->
            if (e == androidx.lifecycle.Lifecycle.Event.ON_STOP) {
                guard.onStop()
                if (rateMatch.gated) startMs = rateMatch.startPos else if (player.currentPosition > 0) startMs = player.currentPosition
                save()
                player.playWhenReady = false; player.stop(); leveler.pause()
                slotRef.getAndSet(null)?.release(); state.sync.release(leaseId); leaseId = null; playCreds = null
            }
            if (e == androidx.lifecycle.Lifecycle.Event.ON_START && guard.stopped) { guard.onStart(); leveler.resume(); retryToken++ }
        }
        lifecycle.addObserver(obs)
        onDispose { lifecycle.removeObserver(obs) }
    }
    LaunchedEffect(Unit) {
        state.sync.leaseLost.collect { id -> if (id == leaseId) { slotRef.getAndSet(null)?.release(); leaseId = null; playCreds = null; startMs = if (rateMatch.gated) rateMatch.startPos else player.currentPosition; if (guard.mayTune()) { state.showToast("Getting the stream slot back\u2026"); retryToken++ } } }
    }
    // 1.17: a priority TV took this login. The slot is already released (StreamGate); stop at once, keep the place.
    var movedBy by remember { mutableStateOf<String?>(null) }
    var movedWaiting by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        state.sync.leaseRevoked.collect { r -> if (r.handle == leaseId) {
            slotRef.getAndSet(null)?.release()
            if (rateMatch.gated) startMs = rateMatch.startPos else if (player.currentPosition > 0) startMs = player.currentPosition
            save(); player.playWhenReady = false; player.stop()
            leaseId = null; playCreds = null; movedBy = r.by; movedWaiting = false
        } }
    }
    LaunchedEffect(movedWaiting) {
        // "Try again": ask now, then every 30 s while the message is up; resume where it left off.
        while (movedWaiting && guard.mayTune()) {
            when (val a = state.sync.acquire(creds, "vod")) {
                is me.proctor.shieldplayer.sync.SyncManager.Access.Ok -> {
                    // M1: the app may have left the screen while acquire() waited; never hold a lease off screen.
                    if (!guard.mayTune()) { state.sync.release(a.leaseId); return@LaunchedEffect }
                    val ns = me.proctor.shieldplayer.StreamSlot("vod")
                    playCreds = a.creds; leaseId = a.leaseId; slotRef.getAndSet(ns)?.release(); state.sync.bindSlot(a.leaseId, ns)
                    a.note?.let(state::showToast)
                    movedBy = null; movedWaiting = false; retryToken++
                }
                is me.proctor.shieldplayer.sync.SyncManager.Access.Busy -> {
                    // 1.50: asking again won't change this one; only the person knows. Its card takes over.
                    if (a.retry == me.proctor.shieldplayer.sync.AwayWords.ANYWAY) {
                        error = me.proctor.shieldplayer.Friendly(me.proctor.shieldplayer.ErrorKind.STREAM_LIMIT, a.message, a.body, a.retry) to "lease"
                        movedBy = null; movedWaiting = false; overlayToken++
                        return@LaunchedEffect
                    }
                    delay(StreamWords.RETRY_MS)
                }
            }
        }
    }

    // The screen saver stays away while this plays or loads, and from one episode to the next.
    KeepScreenOn(itemKeyOf(item)) {
        val nextComes = next != null && nextCancelledFor != itemKey(item) && !state.sleepAtEpisodeEnd
        listOf(ScreenAwake.of(player, stopped = error != null || movedBy != null, ended = player.playbackState == Player.STATE_ENDED && !nextComes, wanted = player.playWhenReady || rateMatch.gated))
    }
    LaunchedEffect(item) { marks = emptyList(); pauseCast = null; castFocus = false; person = null }
    LaunchedEffect(item, retryToken) {
        if (!guard.mayTune() || movedBy != null) return@LaunchedEffect // off screen: never take a lease or open a stream (N2)
        error = null
        queryFormTried = false
        if (playCreds == null || slotRef.get() == null) {
            when (val a = state.sync.acquire(creds, "vod")) {
                is me.proctor.shieldplayer.sync.SyncManager.Access.Ok -> {
                    // H1: acquire suspends (hub lease, provider check); the app may have left the screen meanwhile.
                    if (!guard.mayTune()) { state.sync.release(a.leaseId); return@LaunchedEffect }
                    playCreds = a.creds; leaseId = a.leaseId; me.proctor.shieldplayer.StreamSlot("vod").let { ns -> slotRef.getAndSet(ns)?.release(); state.sync.bindSlot(a.leaseId, ns) }
                    a.note?.let(state::showToast)
                }
                is me.proctor.shieldplayer.sync.SyncManager.Access.Busy -> {
                    buffering = false
                    error = me.proctor.shieldplayer.Friendly(me.proctor.shieldplayer.ErrorKind.STREAM_LIMIT, a.message, a.body, a.retry) to "lease"
                    overlayToken++
                    return@LaunchedEffect
                }
            }
        }
        val pc = playCreds ?: creds
        val uri = DemoMode.vodUri(ctx, pc, itemKey(item)) ?: when (val i = item) {
            is VodItem.Film -> Vod.movieUrl(pc, i.movie.id, i.movie.ext)
            is VodItem.Ep -> i.episodes[i.index].let { e -> Vod.episodeUrl(pc, e.id, e.ext) }
            is VodItem.Replay -> Catchup.pathUrl(pc, i.channel.streamId, i.start, i.stop, state.serverZone)
        }
        currentUri = uri
        player.setMediaItem(mediaItemFor(uri), startMs.coerceAtLeast(0))
        // 1.22 item 6: a movie or show decides its frame rate and switches the TV before any sound (rateMatch's gate);
        // a catch-up replay is live TV for the setting and starts as before.
        val replay = item is VodItem.Replay
        val gated = if (replay) false else rateMatch.beforePrepare(ctx.activity(), player, rateKeys(item, me.proctor.shieldplayer.sync.LeasePolicy.hostOf(creds.server)), startMs.coerceAtLeast(0))
        player.playWhenReady = !gated
        player.prepare()
        if (replay) rateMatch.streamStarted(live = true)
        overlayToken++
        // Living room 1.17 item 15: the toast sat on top of the buttons; the note goes in the top line instead.
        if (startMs > 0 && retryToken == 0) resumeNote = "Resuming from ${formatClock(startMs)}"
    }

    LaunchedEffect(Unit) {
        var n = 0
        while (true) {
            position = player.currentPosition
            duration = player.duration.takeIf { it != C.TIME_UNSET && it > 0 } ?: 0
            // Resume points while playing: once a minute (also on pause, at the end and on the way out), not every few seconds.
            if (++n % 120 == 0 && player.isPlaying) save()
            if (n % 2 == 0) { vodBudget.tick(System.currentTimeMillis()); refusals.tick(System.currentTimeMillis()) }
            delay(500)
        }
    }
    // 1.28.1 (owner 12/7: "sometime when i go to play a movie or show the player and time and all that initial info
    // stays up ... not consistent"): the 5 s hide timer below checks once. A title still loading at that moment kept
    // its controls up until a key press. Now the timer starts again when the picture really starts.
    LaunchedEffect(reallyPlaying) { if (reallyPlaying && overlay) overlayToken++ }
    LaunchedEffect(overlayToken) {
        overlay = true; delay(5000)
        if (me.proctor.shieldplayer.EpisodeQueue.controlsMayHide(player.isPlaying, scrubTarget != null, episodeRow || rowHasFocus)) {
            overlay = false
            // The controls are going: a button inside them must not keep a focus highlight nobody can see act.
            if (rowHasFocus) runCatching { focus.requestFocus() }
        }
    }
    // Scrubbing seeks once you stop pressing, so holding the button doesn't rebuffer at every step.
    LaunchedEffect(scrubToken) {
        if (scrubTarget == null) return@LaunchedEffect
        delay(me.proctor.shieldplayer.ScrubRules.SEEK_AFTER_MS)
        // Held: wait for the key-up (which starts this again); review 1.20 V1: if no Left/Right event has come for a
        // second, the key-up was lost (it went to the Next card or a menu that opened meanwhile), so seek now.
        while (scrubHeld && android.os.SystemClock.uptimeMillis() - lastScrubKeyAt < me.proctor.shieldplayer.ScrubRules.LOST_KEY_UP_MS) delay(100)
        scrubHeld = false
        val target = scrubTarget ?: return@LaunchedEffect
        val from = scrubFrom ?: player.currentPosition
        player.seekTo(target)
        scrubTarget = null; scrubFrom = null
        jumpEvent = from to target
        overlayToken++
    }
    LaunchedEffect(picker) { if (!picker) runCatching { focus.requestFocus() } }
    LaunchedEffect(audioCardClosed) { if (audioCardClosed > 0) runCatching { focus.requestFocus() } }
    // Review 1.20 B B1: once the Episodes tray has gone, focus goes back to the row (closed with Back) or to the player
    // (an episode was picked), tried every frame until it lands; requests from inside the trapped tray were refused.
    LaunchedEffect(episodesPanel) {
        if (episodesPanel) return@LaunchedEffect
        repeat(60) {
            androidx.compose.runtime.withFrameNanos { }
            if (episodeRow) { if (rowHasFocus) return@LaunchedEffect; runCatching { rowFirst.requestFocus() } }
            else { if (boxFocused) return@LaunchedEffect; runCatching { focus.requestFocus() } }
        }
    }
    // After Previous or Next from the row (the clicked button may be gone with the new episode), focus a button
    // that's there: Next episode, else Episodes.
    LaunchedEffect(refocusRow) {
        if (refocusRow == 0) return@LaunchedEffect
        androidx.compose.runtime.withFrameNanos { }
        repeat(60) { androidx.compose.runtime.withFrameNanos { }; if (rowHasFocus) return@LaunchedEffect; runCatching { rowFirst.requestFocus() } }
        if (!rowHasFocus) { episodeRow = false; runCatching { focus.requestFocus() } }
    }
    // Review 1.20 V1: a new title starts with no scrub left over; a card or menu taking focus ends a hold.
    LaunchedEffect(item) { scrubTarget = null; scrubHeld = false; scrubMovedThisHold = 0L; scrubFrom = null; lastJump = null; learnedSkipAt = null }
    // The cast loads only after a real pause (a moment, not a quick tap), once per title, off the main thread.
    LaunchedEffect(playing, item, error) {
        if (playing || error != null || pauseCast != null || item is VodItem.Replay) return@LaunchedEffect
        delay(1_200)
        val forItem = item
        val got = withContext(Dispatchers.IO) { runCatching { PauseCast.load(ctx, state, forItem) }.getOrDefault(emptyList()) }
        if (forItem == item) pauseCast = got
    }
    // Playing again: the cast row goes away, so focus comes back to the player.
    LaunchedEffect(playing) { if (playing && (castFocus || person != null)) { castFocus = false; person = null; runCatching { focus.requestFocus() } } }
    BackHandler(enabled = !picker && audioCard == null) { ExitTiming.backAt = android.os.SystemClock.uptimeMillis(); save(); state.screen = s.returnTo }

    /** The episode row's shown buttons, as indexes into rowReqs (0 Previous, 1 Next episode, 2 Episodes). */
    fun rowShown(): List<Int> = listOfNotNull(0.takeIf { (item as? VodItem.Ep)?.let { it.index > 0 } == true }, 1.takeIf { next != null }, 2)

    fun scrub(direction: Int, k: android.view.KeyEvent) {
        val d = player.duration.takeIf { it != C.TIME_UNSET && it > 0 } ?: return
        scrubHeld = true
        if (k.repeatCount == 0) scrubMovedThisHold = 0L
        if (!me.proctor.shieldplayer.ScrubRules.accept(k.repeatCount, k.eventTime, lastScrubMoveAt)) return
        lastScrubMoveAt = k.eventTime
        val step = me.proctor.shieldplayer.ScrubRules.cappedStep(me.proctor.shieldplayer.ScrubRules.stepMs(k.downTime, k.eventTime), scrubMovedThisHold)
        if (step <= 0) return
        scrubMovedThisHold += step
        if (scrubTarget == null) scrubFrom = player.currentPosition
        scrubTarget = ((scrubTarget ?: player.currentPosition) + direction * step).coerceIn(0, d - 1000)
        scrubToken++
        overlayToken++
    }

    val remaining = if (duration > 0) duration - position else Long.MAX_VALUE
    val chapterIntro = remember(marks, duration) { me.proctor.shieldplayer.Chapters.intro(marks, duration) }
    val learnedIntro = remember((item as? VodItem.Ep)?.show?.id, introTick) { (item as? VodItem.Ep)?.show?.id?.let { introLearner.learned(it) } }
    val (intro, introSource) = me.proctor.shieldplayer.IntroPick.pick(chapterIntro, learnedIntro)
    val credits = remember(marks, duration) { me.proctor.shieldplayer.Chapters.credits(marks, duration) }
    val showId = (item as? VodItem.Ep)?.show?.id
    val learned = remember(showId, item) { showId?.let { learner.learned(it) } }
    val cardAt = me.proctor.shieldplayer.NextCard.showAtRemaining(duration, credits, learned)
    val showNext = next != null && error == null && remaining <= cardAt && nextCancelledFor != itemKey(item) && !picker && person == null
    val showSkip = error == null && !picker && !episodesPanel && person == null && !showNext && me.proctor.shieldplayer.Chapters.showSkip(intro, position)
    LaunchedEffect(showNext, picker, castFocus, person, episodesPanel) { if (scrubHeld) { scrubHeld = false; scrubToken++ } }
    /** A "next" the viewer chose (not the countdown): teaches this show where its credits start. */
    fun teachNext() { if (showId != null && duration > 0) learner.teach(showId, duration - player.currentPosition) }
    fun skipIntro() {
        intro?.let { player.seekTo(it.endMs); position = it.endMs; overlayToken++ }
        if (introSource == me.proctor.shieldplayer.IntroPick.Source.LEARNED) learnedSkipAt = android.os.SystemClock.uptimeMillis()
    }
    /** 1.28: a finished scrub. Forward near the start of an episode teaches the intro; a quick rewind after a learned skip forgets it. */
    fun onJump(from: Long, to: Long) {
        val sid = showId ?: return
        if (chapterIntro != null) return
        if (to < from) {
            val at = learnedSkipAt
            if (at != null && me.proctor.shieldplayer.IntroLearn.undoes(android.os.SystemClock.uptimeMillis() - at, from, to)) {
                introLearner.forget(sid); learnedSkipAt = null; introTick++
            }
            lastJump = null; return
        }
        val j = me.proctor.shieldplayer.IntroLearn.merge(lastJump, from, to); lastJump = j
        if (me.proctor.shieldplayer.IntroLearn.looksLikeIntroSkip(j.first, j.second)) { introLearner.teach(sid, j.first, j.second); introTick++ }
    }
    LaunchedEffect(jumpEvent) { jumpEvent?.let { (f, t) -> jumpEvent = null; onJump(f, t) } }

    Box(
        Modifier.fillMaxSize().background(Color.Black).focusRequester(focus).onFocusChanged { boxFocused = it.isFocused }.focusable().a11y("Player: ${title(item)}, ${subtitle(item) ?: ""}${if (playing) ", playing" else ", paused"}").onKeyEvent { ev ->
            // The picker and the next-episode card sit inside this box: let their buttons have the D-pad.
            // 1.20: the episode row by its real focus too (rowHasFocus): a key the row's buttons didn't use (Left past
            // Previous episode, Right past Episodes) bubbles up here and used to scrub (VodKeys.leftRight).
            // Review 1.20 B B3: the remote's media keys work wherever focus is in the player (the rows, the tray), not only
            // on the video; menus (Options) and the person card keep theirs.
            // Review 1.22 #5: while the start holds the sound (rateMatch.gated) play, pause and seek keys wait; Back still leaves.
            // Review 1.22 B-N9: a key pressed during the gate and let go after it is dropped whole (its key-up too).
            if (ev.type == KeyEventType.KeyUp && gateSwallowed.remove(ev.nativeKeyEvent.downTime)) return@onKeyEvent true
            if (rateMatch.gated && ev.key in setOf(Key.DirectionCenter, Key.Enter, Key.NumPadEnter, Key.MediaPlayPause, Key.MediaPlay, Key.MediaPause, Key.Spacebar,
                    Key.DirectionLeft, Key.DirectionRight, Key.MediaRewind, Key.MediaFastForward)) {
                if (ev.type == KeyEventType.KeyDown) { if (gateSwallowed.size > 16) gateSwallowed.clear(); gateSwallowed += ev.nativeKeyEvent.downTime }
                return@onKeyEvent true
            }
            if (ev.type == KeyEventType.KeyDown && !picker && person == null) when (ev.key) {
                Key.MediaPlayPause -> { player.playWhenReady = !player.playWhenReady; playing = player.playWhenReady; overlayToken++; return@onKeyEvent true }
                Key.MediaPlay -> { player.playWhenReady = true; playing = true; overlayToken++; return@onKeyEvent true }
                Key.MediaPause -> { player.playWhenReady = false; playing = false; overlayToken++; return@onKeyEvent true }
                Key.MediaRewind -> { scrub(-1, ev.nativeKeyEvent); return@onKeyEvent true }
                Key.MediaFastForward -> { scrub(+1, ev.nativeKeyEvent); return@onKeyEvent true }
                else -> {}
            }
            val scrubKey = ev.key == Key.DirectionLeft || ev.key == Key.DirectionRight || ev.key == Key.MediaRewind || ev.key == Key.MediaFastForward
            if (scrubKey) lastScrubKeyAt = android.os.SystemClock.uptimeMillis()
            // Review 1.20 V1: a Left/Right key-up ends a hold wherever focus is now (it used to be dropped below).
            if (scrubKey && ev.type == KeyEventType.KeyUp && scrubHeld) { scrubHeld = false; scrubToken++ }
            val lr = ev.key == Key.DirectionLeft || ev.key == Key.DirectionRight
            val where = when {
                picker || showNext || episodesPanel || person != null -> me.proctor.shieldplayer.VodKeys.Where.OTHER
                episodeRow || rowHasFocus -> me.proctor.shieldplayer.VodKeys.Where.EPISODE_ROW
                castFocus || castHasFocus -> me.proctor.shieldplayer.VodKeys.Where.CAST_ROW
                else -> me.proctor.shieldplayer.VodKeys.Where.VIDEO
            }
            if (where != me.proctor.shieldplayer.VodKeys.Where.VIDEO) {
                if (!lr) return@onKeyEvent false
                return@onKeyEvent when (me.proctor.shieldplayer.VodKeys.leftRight(where, ev.key == Key.DirectionRight)) {
                    me.proctor.shieldplayer.VodKeys.Action.NONE -> {
                        // The episode row (this handler sees the key before the default focus move): move between its
                        // shown buttons by hand; at either end stay put. Never a seek, never into the cast row.
                        if (ev.type == KeyEventType.KeyDown) {
                            val shown = rowShown()
                            val cur = shown.indexOf(rowIndex).coerceAtLeast(0)
                            val nx = me.proctor.shieldplayer.VodKeys.rowMove(shown.size, cur, ev.key == Key.DirectionRight)
                            if (nx != cur) runCatching { rowReqs[shown[nx]].requestFocus() }
                        }
                        true
                    }
                    else -> false // the cast row and menus move their own focus; past their end nothing happens
                }
            }
            val ok = ev.key == Key.DirectionCenter || ev.key == Key.Enter || ev.key == Key.NumPadEnter
            if (ev.type == KeyEventType.KeyUp) {
                if (ok) {
                    val press = okHold.up(ev.nativeKeyEvent.downTime, ev.nativeKeyEvent.eventTime)
                    when (me.proctor.shieldplayer.VodKeys.okUp(press, error != null, showSkip)) {
                        me.proctor.shieldplayer.VodKeys.Action.OPTIONS -> picker = true // opens after the key-up, never under the finger
                        me.proctor.shieldplayer.VodKeys.Action.RETRY -> if (elsewhere) openElsewhere() else tryAgain()
                        me.proctor.shieldplayer.VodKeys.Action.SKIP_INTRO -> skipIntro() // the Skip Intro button is up: OK skips
                        me.proctor.shieldplayer.VodKeys.Action.PLAY_PAUSE -> { player.playWhenReady = !player.playWhenReady; playing = player.playWhenReady; overlayToken++ }
                        else -> {} // 1.20: a key-up whose key-down went elsewhere (a button, a menu) does nothing
                    }
                    return@onKeyEvent true
                }
                // 1.20: letting go of Left or Right is when the scrub seeks (after a short quiet, so taps add up).
                if (ev.key == Key.DirectionLeft || ev.key == Key.DirectionRight || ev.key == Key.MediaRewind || ev.key == Key.MediaFastForward) {
                    scrubHeld = false; scrubToken++; return@onKeyEvent true
                }
                return@onKeyEvent false
            }
            when (ev.key) {
                Key.DirectionCenter, Key.Enter, Key.NumPadEnter -> { ev.nativeKeyEvent.let { k -> okHold.down(k.downTime, k.eventTime, k.repeatCount, k.isLongPress) }; true }
                Key.MediaPlayPause, Key.Spacebar -> { player.playWhenReady = !player.playWhenReady; overlayToken++; true }
                Key.MediaPlay -> { player.playWhenReady = true; overlayToken++; true }
                Key.MediaPause -> { player.playWhenReady = false; overlayToken++; true }
                Key.DirectionLeft, Key.MediaRewind -> { scrub(-1, ev.nativeKeyEvent); true }
                Key.DirectionRight, Key.MediaFastForward -> { scrub(+1, ev.nativeKeyEvent); true }
                // Owner bug (1.17): the cast row sits under the controls, so Down goes into it (PauseCastNav).
                Key.DirectionDown -> {
                    when (PauseCastNav.downFromControls(item is VodItem.Ep, !playing && scrubTarget == null, !pauseCast.isNullOrEmpty())) {
                        PauseCastNav.Target.EPISODES -> { episodeRow = true; overlayToken++ }
                        PauseCastNav.Target.CAST -> { castFocus = true; overlayToken++ }
                        else -> picker = true
                    }
                    true
                }
                Key.Menu, Key.Captions -> { picker = true; true }
                Key.DirectionUp -> { overlayToken++; true }
                Key.Info -> { overlayToken++; true }
                // Media Next / Previous (and Channel Up / Down) jump episodes from anywhere in the player.
                else -> me.proctor.shieldplayer.EpisodeQueue.jumpFor(ev.nativeKeyEvent.keyCode)?.takeIf { item is VodItem.Ep }?.let { d ->
                    if (d > 0) { if (next != null) { teachNext(); playNext() } else state.showToast("This is the last episode.") }
                    else if (!playPrevious()) state.showToast("This is the first episode.")
                    overlayToken++; true
                } ?: false
            }
        }
    ) {
        AndroidView(factory = { c ->
            PlayerView(c).apply {
                layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                useController = false; isFocusable = false; descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
                resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                setShowBuffering(PlayerView.SHOW_BUFFERING_NEVER)
                subtitleView?.let { subStyle.applyTo(it) }
                this.player = player
            }
        }, update = { v -> v.resizeMode = me.proctor.shieldplayer.PictureSound.resize(pictureMode) }, modifier = Modifier.fillMaxSize().graphicsLayer {
            // The Episodes tray: the video keeps playing above it, a little smaller and dimmer.
            val k = trayAnim.value
            scaleX = 1f - 0.42f * k; scaleY = 1f - 0.42f * k; alpha = 1f - 0.35f * k
            transformOrigin = androidx.compose.ui.graphics.TransformOrigin(0.5f, 0.06f)
        })

        // 1.22 item 6: the title's art stays up while the gate holds the sound (the picture may run silently underneath).
        if (!firstFrame || rateMatch.gated) LoadingArt(item)
        if ((buffering || reconnecting || checkingLogin) && error == null) Box(Modifier.align(Alignment.Center)) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Spinner(64.dp, Color.White)
                if (reconnecting || checkingLogin) TvText(if (reconnecting) "Reconnecting\u2026" else me.proctor.shieldplayer.sync.AwayWords.CHECKING, color = Color.White, modifier = Modifier.padding(top = 12.dp))
            }
        }
        error?.let { (f, code) -> PlaybackErrorCard(f, code, canZap = false, elsewhere = elsewhere, modifier = Modifier.align(Alignment.Center)) }

        AnimatedVisibility((overlay || !playing || scrubTarget != null || episodeRow) && !episodesPanel, enter = fadeIn(), exit = fadeOut(), modifier = Modifier.fillMaxSize()) {
            Box(Modifier.fillMaxSize()) {
                Box(Modifier.fillMaxWidth().height(170.dp).background(Brush.verticalGradient(listOf(Color(0xE6000000), Color.Transparent))))
                TopInfo(title(item), listOfNotNull(subtitle(item), resumeNote, state.profile?.takeIf { state.profiles.size > 1 }?.let { "Profile: ${it.name}" }).joinToString("  \u00B7  ").ifEmpty { null })
                Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(240.dp).background(Brush.verticalGradient(listOf(Color.Transparent, Color(0xF2000000)))))
                Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(start = Dims.gutter, end = Dims.gutter, bottom = 30.dp)) {
                    if (!playing && scrubTarget == null) TitleText("❚❚  Paused", color = Color.White, size = TvType.rowTitle)
                    Spacer(Modifier.height(14.dp))
                    ScrubBar(position, duration, scrubTarget, marks)
                    Spacer(Modifier.height(12.dp))
                    // 1.17: the times always have their room; the key hints (first few starts only) take what's left.
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        TvText(formatClock(scrubTarget ?: position), color = Color.White, weight = t.titleWeight)
                        Box(Modifier.weight(1f).padding(horizontal = 16.dp).clipToBounds(), contentAlignment = Alignment.Center) {
                            Hints(fit = true, hints = arrayOf("OK" to (if (showSkip) "Skip intro" else if (playing) "Pause" else "Play"), *(if (!playing && !pauseCast.isNullOrEmpty() && item !is VodItem.Ep) arrayOf("\u25BC" to "Cast") else emptyArray()), "◀ ▶" to "Skip 10 s", *(if (item is VodItem.Ep) arrayOf("\u25BC" to me.proctor.shieldplayer.EpisodeQueue.downHint((item as? VodItem.Ep)?.let { it.index > 0 } == true, next != null)) else emptyArray()), "Hold OK" to "Audio & subtitles"),
                                modifier = Modifier.fillMaxWidth()) // item 15: whole hints only; one that doesn't fit is left out, never cut to "Au"
                        }
                        if (duration > 0) TvText(me.proctor.shieldplayer.PlayerTimes.leftAndEnds(scrubTarget ?: position, duration, System.currentTimeMillis(), android.text.format.DateFormat.is24HourFormat(androidx.compose.ui.platform.LocalContext.current)),
                            color = Color.White, weight = t.titleWeight, maxLines = 1)
                    }
                    (item as? VodItem.Ep)?.let { ep ->
                        val prev = ep.episodes.getOrNull(ep.index - 1)
                        Spacer(Modifier.height(12.dp))
                        // Always there for a series: Previous, Next (with what's next) and the episode list.
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.onPreviewKeyEvent { ev ->
                                if (ev.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                                when (ev.key) {
                                    Key.DirectionUp, Key.Back -> { episodeRow = false; rowHadFocus = false; runCatching { focus.requestFocus() }; true }
                                    // Paused with a cast row: Down goes into it (controls, episodes row, cast); else the tray.
                                    Key.DirectionDown -> { if (PauseCastNav.downFromEpisodes(!playing && scrubTarget == null, !pauseCast.isNullOrEmpty()) == PauseCastNav.Target.CAST) castFocus = true else episodesPanel = true; true }
                                    else -> false
                                }
                            }.onFocusChanged {
                                rowHasFocus = it.hasFocus
                                if (it.hasFocus) rowHadFocus = true
                                else if (me.proctor.shieldplayer.EpisodeQueue.leftRow(episodeRow, rowHadFocus, false, episodesPanel || picker)) { episodeRow = false; rowHadFocus = false }
                            }) {
                            // Down lands on Next episode when there is one (1.13 QA: Next is one press away and stands out).
                            val first = me.proctor.shieldplayer.EpisodeQueue.firstFocus(prev != null, next != null)
                            // Each button also has its own requester (review 1.20 V2) and reports when it has focus.
                            fun at(b: me.proctor.shieldplayer.EpisodeQueue.Button): Modifier {
                                val i = when (b) { me.proctor.shieldplayer.EpisodeQueue.Button.PREVIOUS -> 0; me.proctor.shieldplayer.EpisodeQueue.Button.NEXT -> 1; me.proctor.shieldplayer.EpisodeQueue.Button.EPISODES -> 2 }
                                val m = Modifier.focusRequester(rowReqs[i]).onFocusChanged { if (it.isFocused) rowIndex = i }
                                return if (first == b) m.focusRequester(rowFirst) else m
                            }
                            if (prev != null) PillButton("\u23EE  Previous episode", onClick = { playPrevious(); episodeRow = true; refocusRow++; overlayToken++ }, modifier = at(me.proctor.shieldplayer.EpisodeQueue.Button.PREVIOUS))
                            // 1.25.1 (a viewer): not filled while unfocused. Paused, a filled Next looked selected, so OK seemed to
                            // mean "next episode" when it resumes. Only the focused button is lit; "Next: S:E" names it.
                            if (next != null) PillButton("Next episode  \u23ED", onClick = { teachNext(); playNext(); episodeRow = true; refocusRow++; overlayToken++ },
                                modifier = at(me.proctor.shieldplayer.EpisodeQueue.Button.NEXT))
                            PillButton("\u2630  Episodes", onClick = { episodesPanel = true },
                                modifier = at(me.proctor.shieldplayer.EpisodeQueue.Button.EPISODES))
                            next?.let { n -> TvText("Next: S${n.season}:E${n.number} \u201C${n.title}\u201D", color = Color.White.copy(alpha = 0.85f), maxLines = 1) }
                        }
                        if (episodeRow) LaunchedEffect(ep.index) {
                            // 1.20 (garage): Down with the controls hidden faded them in, tried focus once after 30 ms
                            // (before the row was there), gave up at 230 ms and left the row unfocused, so the next Right
                            // scrubbed and OK paused. Now it tries every frame until the row takes focus (up to 1 s).
                            var tries = 0
                            while (!rowHasFocus && tries < 60) { androidx.compose.runtime.withFrameNanos { }; runCatching { rowFirst.requestFocus() }; tries++ }
                            // If focus never arrived, don't leave the player holding a row nobody is in (keys would go nowhere).
                            if (episodeRow && !rowHasFocus && !episodesPanel && !picker) { episodeRow = false; runCatching { focus.requestFocus() } }
                        }
                    }
                    // 1.10 cast row, under the controls (and the episodes row): Down goes in, Up or Back comes out.
                    val cast = pauseCast
                    if (!playing && scrubTarget == null && !cast.isNullOrEmpty()) {
                        Spacer(Modifier.height(10.dp))
                        Box(Modifier.onFocusChanged { castHasFocus = it.hasFocus }) {
                            PauseCastRow(PauseCast.heading(item), cast, castFirst, onPick = { castFocus = false; person = it }, onLeave = { castFocus = false; runCatching { focus.requestFocus() } })
                        }
                        if (castFocus) LaunchedEffect(Unit) { delay(30); runCatching { castFirst.requestFocus() } }
                    }
                }
            }
        }

        AnimatedVisibility(
            showNext, modifier = Modifier.align(Alignment.BottomEnd).padding(end = Dims.gutter, bottom = 150.dp),
            enter = fadeIn() + slideInHorizontally { it / 3 }, exit = fadeOut() + slideOutHorizontally { it / 3 },
        ) {
            if (next != null) NextEpisodeCard("S${next.season}:E${next.number}  ${next.title}", rememberNextStill(state, item as? VodItem.Ep, next),
                onPlay = { playNext() }, onPlayNow = { teachNext(); playNext() }, onCancel = { nextCancelledFor = itemKey(item); runCatching { focus.requestFocus() } })
        }

        // Skip Intro: from the file's own chapter markers, else what this TV learned from the viewer's skips. It doesn't take focus; OK presses it while it's up.
        AnimatedVisibility(showSkip, modifier = Modifier.align(Alignment.BottomEnd).padding(end = Dims.gutter, bottom = 150.dp),
            enter = fadeIn() + slideInHorizontally { it / 3 }, exit = fadeOut() + slideOutHorizontally { it / 3 }) {
            Panel(color = t.text, radius = 28.dp, modifier = Modifier.a11y("Skip intro, press OK")) {
                Row(Modifier.padding(horizontal = 22.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    TvText("Skip intro  \u23ED", color = t.backgroundSolid, weight = t.titleWeight)
                    Spacer(Modifier.width(12.dp))
                    TvText("OK", color = t.backgroundSolid.copy(alpha = 0.7f), size = TvType.small, weight = t.titleWeight)
                }
            }
        }

        AnimatedVisibility(episodesPanel && item is VodItem.Ep, modifier = Modifier.align(Alignment.BottomCenter),
            enter = slideInVertically { it } + fadeIn(), exit = slideOutVertically { it } + fadeOut()) {
            (item as? VodItem.Ep)?.let { ep ->
                // Review 1.20 B B1: no focus request from inside the trapped tray (the trap refuses it); the effect below
                // puts focus back once the tray has gone.
                EpisodesTray(state, ep, onPick = { show, eps, idx -> episodesPanel = false; episodeRow = false; playEpisode(show, eps, idx) },
                    onOpenShow = { sh -> save(); state.screen = me.proctor.shieldplayer.Screen.ShowDetail(sh, me.proctor.shieldplayer.Screen.Browse(me.proctor.shieldplayer.Tab.SHOWS)) },
                    onDismiss = { episodesPanel = false })
            }
        }
        person?.let { p ->
            PersonPanel(state, p, PauseCast.playingId(item), onOpen = { hit ->
                save()
                state.screen = when (hit) {
                    is me.proctor.shieldplayer.CastMatch.Hit.Film -> me.proctor.shieldplayer.Screen.MovieDetail(hit.movie, me.proctor.shieldplayer.Screen.Browse(me.proctor.shieldplayer.Tab.MOVIES))
                    is me.proctor.shieldplayer.CastMatch.Hit.Series -> me.proctor.shieldplayer.Screen.ShowDetail(hit.show, me.proctor.shieldplayer.Screen.Browse(me.proctor.shieldplayer.Tab.SHOWS))
                }
            }, onDismiss = { person = null; castFocus = true })
        }
        if (picker) TrackPicker(
            state, player, tracksVersion,
            extras = (if (elsewhere) listOf<Pair<String, () -> Unit>>(TRY_AGAIN to { tryAgain() }) else emptyList()) + playerToolExtras(state, ctx, "vod:" + itemKey(item), pictureMode, { pictureMode = it }, audioDelay, { audioDelay = it; delayProc.delayMs = it }, episode = item is VodItem.Ep),
            online = if (memKey == null) null else OnlineSubsUi(
                status = onlineStatus ?: if (fetching) "Working\u2026" else null,
                results = onlineResults,
                activeFileId = onlineFileId,
                // A pick loads it, closes the menu and says so ("Subtitles: English (OpenSubtitles)").
                onPick = { r -> picker = false; scope.launch { fetchOnline(r.language.ifBlank { searchLang ?: onlineLang ?: subSettings.preferred }, r) } },
                // The menu stays open: "Searching OpenSubtitles…" in place, then the results with focus on the first.
                onSearch = if (onlineResults.isEmpty() && !fetching && !searching) ({ searchJob = scope.launch { searchOnline(searchLang ?: subSettings.preferred) } }) else null,
                searching = searching,
                langName = { langName(it) },
                onOtherLanguage = if (!searching && onlineResults.isEmpty() && searchLang != null) ({
                    val next = OnlineSubsFlow.nextLanguage(searchLang!!, subSettings.languages)
                    searchJob = scope.launch { searchOnline(next) }
                }) else null,
                otherLanguageLabel = searchLang?.let { "Search in ${langName(OnlineSubsFlow.nextLanguage(it, subSettings.languages))}" },
            ),
            sync = if (memKey == null) null else SyncUi(offsetMs, onlineFile != null, onNudge = { nudge(it) }, onReset = { nudge(null) }),
            onSubtitleChoice = { on, lang -> memKey?.let { k -> subSettings.memory.update(k, me.proctor.shieldplayer.subs.SubMemory(on, lang, null, offsetMs)) { it.copy(on = on, language = lang ?: it.language) } } },
            onOpenElsewhere = if (me.proctor.shieldplayer.ExternalPlayer.usable(player.currentMediaItem?.localConfiguration?.uri?.toString())) ({ openElsewhere() }) else null, videoBad = videoBad,
        ) { searchJob?.cancel(); searchJob = null; searching = false; picker = false } // Back cancels a search in progress
        // The card never takes focus from something else on screen (an error card, a panel): then the message is the
        // toast it always was, and Options keeps "Open in another player".
        val audioCardBusy = me.proctor.shieldplayer.AudioCardRule.busy(error != null, picker, episodesPanel, person != null, movedBy != null)
        LaunchedEffect(audioCard, audioCardBusy) { val m = audioCard; if (m != null && audioCardBusy) { audioCard = null; state.showToast(m) } }
        if (!audioCardBusy) audioCard?.let { msg ->
            AudioProblemCard(msg, onOpen = if (me.proctor.shieldplayer.ExternalPlayer.usable(player.currentMediaItem?.localConfiguration?.uri?.toString())) ({ openElsewhere() }) else null,
                onDismiss = { audioCard = null; audioCardClosed++ })
        }
        // Item 15: above the scrub bar and the episode buttons, never on top of them.
        Toast(state.toast, bottom = 196.dp)
        movedBy?.let { by ->
            StreamMovedScreen(by, state.sync.poolSize(), movedWaiting, onTryAgain = { movedWaiting = true },
                onOk = { movedBy = null; movedWaiting = false; save(); state.screen = s.returnTo })
        }
    }
}

/** Progress track and a thumb; while scrubbing, a bigger thumb shows where you'll land before it seeks. */
@Composable
private fun ScrubBar(position: Long, duration: Long, target: Long?, marks: List<me.proctor.shieldplayer.ChapterMark> = emptyList()) {
    val t = theme
    val shown = target ?: position
    val frac = if (duration > 0) (shown.toFloat() / duration).coerceIn(0f, 1f) else 0f
    val playedFrac = if (duration > 0) (position.toFloat() / duration).coerceIn(0f, 1f) else 0f
    // 1.17: a thin bar (thicker while scrubbing), with a small gap at each chapter start the file carries.
    val barH = if (target != null) 6.dp else 4.dp
    BoxWithConstraints(Modifier.fillMaxWidth().height(22.dp)) {
        val w = maxWidth
        Box(Modifier.align(Alignment.CenterStart).fillMaxWidth().height(barH).clip(RoundedCornerShape(3.dp)).background(Color.White.copy(alpha = 0.25f)))
        Box(Modifier.align(Alignment.CenterStart).fillMaxWidth(playedFrac).height(barH).clip(RoundedCornerShape(3.dp)).background(t.accent))
        if (target != null) {
            val a = minOf(playedFrac, frac)
            val b = maxOf(playedFrac, frac)
            Box(Modifier.align(Alignment.CenterStart).offset(x = w * a).width(w * (b - a)).height(barH).background(Color.White.copy(alpha = 0.6f)))
        }
        me.proctor.shieldplayer.PlayerTimes.chapterTicks(marks, duration).forEach { f ->
            Box(Modifier.align(Alignment.CenterStart).offset(x = w * f - 1.5.dp).width(3.dp).height(barH + 2.dp).background(Color.Black.copy(alpha = 0.85f)))
        }
        val thumb = if (target != null) 22.dp else 16.dp
        Box(Modifier.align(Alignment.CenterStart).offset(x = w * frac - thumb / 2).size(thumb).clip(CircleShape).background(Color.White))
    }
}

@Composable
private fun NextEpisodeCard(label: String, still: String?, onPlay: () -> Unit, onPlayNow: () -> Unit, onCancel: () -> Unit) {
    val t = theme
    val play = remember { FocusRequester() }
    var seconds by remember { mutableIntStateOf(NEXT_COUNTDOWN_S) }
    // 1.17: the end of an episode is a decision point: the next one's still, a countdown that fills Play now, Cancel.
    val fill = remember { androidx.compose.animation.core.Animatable(0f) }
    LaunchedEffect(Unit) {
        runCatching { play.requestFocus() }
        launch { fill.animateTo(1f, androidx.compose.animation.core.tween(NEXT_COUNTDOWN_S * 1000, easing = androidx.compose.animation.core.LinearEasing)) }
        while (seconds > 0) { delay(1000); seconds-- }
        onPlay()
    }
    Panel(Modifier.width(400.dp).trapFocus(), color = t.overlayPanel) {
        Column {
            val img = me.proctor.shieldplayer.rememberImage(still, me.proctor.shieldplayer.ImgSpec.BACKDROP)
            if (img != null) Box(Modifier.fillMaxWidth().height(200.dp)) {
                androidx.compose.foundation.Image(img, null, contentScale = androidx.compose.ui.layout.ContentScale.Crop, modifier = Modifier.fillMaxSize())
                Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0.5f to Color.Transparent, 1f to t.overlayPanel)))
            }
            Column(Modifier.padding(start = 22.dp, end = 22.dp, bottom = 22.dp, top = if (img != null) 0.dp else 22.dp)) {
                TvText("NEXT EPISODE", color = t.accent, size = 18.sp, weight = t.titleWeight)
                Spacer(Modifier.height(4.dp))
                TitleText(label, size = TvType.rowTitle)
                Spacer(Modifier.height(14.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    PillButton("▶  Play now  \u00B7  $seconds s", onClick = onPlayNow, primary = true, modifier = Modifier.focusRequester(play).drawWithContent {
                        drawContent()
                        // The countdown fills the button from the left as the seconds run out.
                        drawRect(Color.White.copy(alpha = 0.28f), size = size.copy(width = size.width * fill.value))
                    })
                    PillButton("Cancel", onClick = onCancel)
                }
            }
        }
    }
}

/** The next episode's still: TMDB's, else the provider's episode image, else the show's backdrop. */
@Composable
private fun rememberNextStill(state: AppState, cur: VodItem.Ep?, next: me.proctor.shieldplayer.Episode): String? {
    val show = cur?.show ?: return next.image
    val d = rememberTmdb(true, show.tmdb, show.title, show.year)
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val tmdbStill by androidx.compose.runtime.produceState<String?>(null, d?.id, next.season, next.number) {
        val id = d?.id ?: return@produceState
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            runCatching { me.proctor.shieldplayer.Tmdb.season(ctx, id, next.season) }.getOrNull()?.firstOrNull { it.episode == next.number }?.still
        }?.let { me.proctor.shieldplayer.Tmdb.still(it, state.light) }
    }
    return tmdbStill ?: next.image ?: show.backdrop
}

/** Title top left and a small muted clock top right, plain text over the top scrim (1.17: no boxed panels). */
@Composable
fun TopInfo(title: String, subtitle: String?) {
    Row(Modifier.fillMaxWidth().padding(horizontal = Dims.gutter, vertical = 24.dp), verticalAlignment = Alignment.Top) {
        Column(Modifier.weight(1f)) {
            TitleText(title, color = Color.White, size = TvType.rowTitle)
            subtitle?.let { TvText(it, color = Color.White.copy(alpha = 0.8f)) }
        }
        Spacer(Modifier.width(24.dp))
        ClockText(size = TvType.body, color = Color.White.copy(alpha = 0.75f))
    }
}


/**
 * The Episodes tray (Amazon-style): slides up under the playing video. Season selector, then the season's
 * episodes (stills, numbers, titles, progress, watched, now playing), then More like this.
 * Left and Right move along a row, Up and Down between rows; OK plays; Back (or Up from the top) closes.
 */
@kotlin.OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun EpisodesTray(state: AppState, cur: VodItem.Ep, onPick: (me.proctor.shieldplayer.Show, List<me.proctor.shieldplayer.Episode>, Int) -> Unit,
                         onOpenShow: (me.proctor.shieldplayer.Show) -> Unit, onDismiss: () -> Unit) {
    val t = theme
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val curEp = cur.episodes[cur.index]
    var info by remember { mutableStateOf<me.proctor.shieldplayer.SeriesInfo?>(null) }
    var season by remember { mutableIntStateOf(curEp.season) }
    var stills by remember { mutableStateOf<Map<Int, String>>(emptyMap()) }
    val epFocus = remember { FocusRequester() }
    androidx.activity.compose.BackHandler { onDismiss() }
    LaunchedEffect(Unit) {
        val c = state.creds
        info = if (c == null) null else kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            if (me.proctor.shieldplayer.DemoMode.isDemo(c.server)) me.proctor.shieldplayer.DemoMode.seriesInfo(cur.show)
            else runCatching { me.proctor.shieldplayer.XtreamClient(c).seriesInfo(cur.show.id) }.getOrNull()
        }
    }
    // Episode stills from TMDB when there's a key (one cached request per season).
    LaunchedEffect(season, info) {
        stills = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            val d = me.proctor.shieldplayer.Tmdb.show(ctx, info?.tmdbId ?: cur.show.tmdb, cur.show.title, cur.show.year) ?: return@withContext emptyMap()
            me.proctor.shieldplayer.Tmdb.season(ctx, d.id, season).filter { it.still != null }.associate { it.episode to me.proctor.shieldplayer.Tmdb.still(it.still, state.light)!! }
        }
    }
    val watched = state.watchedCodes(cur.show)
    val seasons = info?.seasons ?: listOf(curEp.season)
    val eps = info?.episodes?.get(season) ?: cur.episodes.filter { it.season == season }
    val more = remember(cur.show.id) { state.library.shows.filter { it.categoryId == cur.show.categoryId && it.id != cur.show.id }.take(20) }
    LaunchedEffect(Unit) { kotlinx.coroutines.delay(60); runCatching { epFocus.requestFocus() } }
    // 1.20 VOD pass (garage): Back in the tray only moved focus out of it (Compose's Back is a focus "exit" first) and the
    // tray stayed up over the video. Trapped like the other panels, Back reaches its BackHandler and closes it at once.
    Column(Modifier.fillMaxWidth().trapFocus().background(Brush.verticalGradient(listOf(Color.Transparent, Color(0xE6000000), Color(0xFA000000)))).padding(top = 40.dp, bottom = 18.dp)) {
        Row(Modifier.padding(start = Dims.gutter), verticalAlignment = Alignment.CenterVertically) {
            TitleText(cur.show.title, size = TvType.rowTitle, color = Color.White)
            Spacer(Modifier.width(16.dp))
            TvText("Back to close", color = Color.White.copy(alpha = 0.6f), size = TvType.small)
        }
        if (seasons.size > 1) androidx.compose.foundation.lazy.LazyRow(contentPadding = PaddingValues(horizontal = Dims.gutter), horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.padding(top = 8.dp).onPreviewKeyEvent { ev ->
                if (ev.type == KeyEventType.KeyDown && ev.key == Key.DirectionUp) { onDismiss(); true } else false }) {
            items(seasons.size) { i -> val s = seasons[i]
                val w = info?.episodes?.get(s).orEmpty().count { me.proctor.shieldplayer.sync.NewEpisodes.code(it.season, it.number) in watched }
                PillButton("Season $s" + if (w > 0) " \u00B7 $w/${info?.episodes?.get(s).orEmpty().size}" else "", selected = s == season, onClick = { season = s }) }
        }
        val listState = androidx.compose.foundation.lazy.rememberLazyListState()
        LaunchedEffect(season, eps.size) { eps.indexOfFirst { it.id == curEp.id }.takeIf { it > 0 }?.let { listState.scrollToItem(it) } }
        CompositionLocalProvider(androidx.compose.foundation.gestures.LocalBringIntoViewSpec provides rememberPivotSpec(Dims.gutter)) {
            androidx.compose.foundation.lazy.LazyRow(state = listState, contentPadding = PaddingValues(start = Dims.gutter, end = 200.dp, top = 12.dp, bottom = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(16.dp),
                modifier = Modifier.onPreviewKeyEvent { ev -> if (ev.type == KeyEventType.KeyDown && ev.key == Key.DirectionUp && seasons.size <= 1) { onDismiss(); true } else false }) {
                items(eps.size, key = { eps[it].id }) { i ->
                    val e = eps[i]
                    val isCur = e.id == curEp.id
                    val focusMod = if (isCur || (i == 0 && eps.none { it.id == curEp.id })) Modifier.focusRequester(epFocus) else Modifier
                    TrayEpisodeCard(e, stills[e.number] ?: e.image, state.resumeFor('e', e.id)?.progress, me.proctor.shieldplayer.sync.NewEpisodes.code(e.season, e.number) in watched, isCur, focusMod) { val (q, k) = me.proctor.shieldplayer.EpisodeQueue.forEpisode(info, e, eps); onPick(cur.show, q, k) }
                }
            }
        }
        if (more.isNotEmpty()) {
            TvText("More like this", color = Color.White, weight = t.titleWeight, modifier = Modifier.padding(start = Dims.gutter, top = 6.dp))
            androidx.compose.foundation.lazy.LazyRow(contentPadding = PaddingValues(start = Dims.gutter, end = 200.dp, top = 8.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                items(more.size) { i -> val sh = more[i]
                    androidx.tv.material3.Surface(onClick = { onOpenShow(sh) }, modifier = Modifier.a11y("Show: ${sh.title}").width(150.dp).height(84.dp),
                        shape = androidx.tv.material3.ClickableSurfaceDefaults.shape(RoundedCornerShape(10.dp)),
                        border = androidx.tv.material3.ClickableSurfaceDefaults.border(focusedBorder = androidx.tv.material3.Border(androidx.compose.foundation.BorderStroke(3.dp, t.focusBorder)))) {
                        val img = me.proctor.shieldplayer.rememberImage(sh.backdrop ?: sh.cover, me.proctor.shieldplayer.ImgSpec.POSTER)
                        if (img != null) androidx.compose.foundation.Image(img, null, contentScale = androidx.compose.ui.layout.ContentScale.Crop, modifier = Modifier.fillMaxSize())
                        else TvText(sh.title, size = TvType.small, modifier = Modifier.padding(8.dp))
                    }
                }
            }
        }
    }
}

@Composable
private fun TrayEpisodeCard(e: me.proctor.shieldplayer.Episode, image: String?, progress: Float?, watched: Boolean, playing: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val t = theme
    Column(Modifier.width(256.dp)) {
        androidx.tv.material3.Surface(onClick = onClick, modifier = modifier.a11y("Episode ${e.number}: ${e.title}" + (if (playing) ", now playing" else "") + if (watched) ", watched" else "").width(256.dp).height(144.dp),
            shape = androidx.tv.material3.ClickableSurfaceDefaults.shape(RoundedCornerShape(12.dp)),
            colors = androidx.tv.material3.ClickableSurfaceDefaults.colors(containerColor = t.tile, focusedContainerColor = t.tileFocused),
            scale = androidx.tv.material3.ClickableSurfaceDefaults.scale(focusedScale = 1.06f),
            border = androidx.tv.material3.ClickableSurfaceDefaults.border(
                border = if (playing) androidx.tv.material3.Border(androidx.compose.foundation.BorderStroke(2.dp, t.accent)) else androidx.tv.material3.Border.None,
                focusedBorder = androidx.tv.material3.Border(androidx.compose.foundation.BorderStroke(4.dp, t.focusBorder)))) {
            Box(Modifier.fillMaxSize()) {
                val img = me.proctor.shieldplayer.rememberImage(image, me.proctor.shieldplayer.ImgSpec.POSTER)
                if (img != null) androidx.compose.foundation.Image(img, null, contentScale = androidx.compose.ui.layout.ContentScale.Crop, modifier = Modifier.fillMaxSize())
                else Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { TitleText("E${e.number}", color = t.textMuted) }
                if (playing) androidx.tv.material3.Text("\u25B6 Now playing", color = Color.White, fontSize = 16.sp, fontWeight = t.titleWeight,
                    modifier = Modifier.align(Alignment.TopStart).padding(8.dp).background(t.accent.copy(alpha = 0.9f), RoundedCornerShape(6.dp)).padding(horizontal = 6.dp, vertical = 1.dp))
                if (watched) androidx.tv.material3.Text("\u2713", color = Color.White, fontSize = 20.sp, fontWeight = t.titleWeight,
                    modifier = Modifier.align(Alignment.TopEnd).padding(8.dp).background(Color(0xCC1E8E3E), RoundedCornerShape(10.dp)).padding(horizontal = 7.dp))
                progress?.let { p -> Box(Modifier.align(Alignment.BottomStart).fillMaxWidth(p.coerceIn(0f, 1f)).height(4.dp).background(t.accent)) }
            }
        }
        Spacer(Modifier.height(6.dp))
        TvText("E${e.number}  ${e.title}", color = Color.White, size = TvType.small, maxLines = 1)
    }
}


/** A stable key for "which title is playing" (a new one shows its art until its first picture). */
private fun itemKeyOf(i: VodItem): String = when (i) {
    is VodItem.Film -> "m:" + i.movie.id
    is VodItem.Ep -> "e:" + (i.episodes.getOrNull(i.index)?.id ?: i.index.toString())
    is VodItem.Replay -> "r:" + i.channel.streamId + "@" + i.start
}

/**
 * 1.18 (living room "black blip"): what shows while a title starts. The episode still or the show's backdrop, else
 * a blurred wash of the movie's poster, dimmed under the spinner, instead of a black screen. Art the browse screens
 * already loaded comes from the memory cache, so it's there on the first frame.
 */
@Composable
private fun LoadingArt(item: VodItem) {
    val (url, spec) = when (item) {
        is VodItem.Film -> item.movie.poster to me.proctor.shieldplayer.ImgSpec.WASH
        is VodItem.Ep -> (item.episodes.getOrNull(item.index)?.image ?: item.show.backdrop ?: item.show.cover) to
            (if (item.episodes.getOrNull(item.index)?.image != null || item.show.backdrop != null) me.proctor.shieldplayer.ImgSpec.BACKDROP else me.proctor.shieldplayer.ImgSpec.WASH)
        is VodItem.Replay -> item.channel.logo to me.proctor.shieldplayer.ImgSpec.WASH
    }
    val img = me.proctor.shieldplayer.rememberImage(url, spec) ?: return
    Box(Modifier.fillMaxSize().probe("vod_loading_art")) {
        androidx.compose.foundation.Image(img, null, contentScale = androidx.compose.ui.layout.ContentScale.Crop, modifier = Modifier.fillMaxSize())
        Box(Modifier.fillMaxSize().background(Color(0x99000000)))
    }
}

/** 1.22 item 7a: the keys a measured frame rate is remembered under (the title, then its series). */
internal fun rateKeys(i: VodItem, provider: String?): List<String> {
    // Review 1.22 #3: ids are only unique within one provider, so the key carries a short hash of its host.
    val p = (provider ?: "").hashCode().toUInt().toString(36)
    return when (i) {
        is VodItem.Film -> listOf(me.proctor.shieldplayer.RateMemory.titleKey('m', "$p/${i.movie.id}"))
        is VodItem.Ep -> listOf(me.proctor.shieldplayer.RateMemory.titleKey('e', "$p/${i.episodes[i.index].id}"), me.proctor.shieldplayer.RateMemory.titleKey('s', "$p/${i.show.id}"))
        is VodItem.Replay -> emptyList()
    }
}

/** The name the problem log gives what plays: "Blade Runner 2099 S1:E1", a movie's title, or the channel for a replay. */
internal fun problemTitle(i: VodItem): String = when (i) {
    is VodItem.Film -> i.movie.title
    is VodItem.Ep -> i.episodes[i.index].let { "${i.show.title} S${it.season}:E${it.number}" }
    is VodItem.Replay -> i.channel.name + " (replay)"
}

/** Review 1.22 A-B1: when the first-tracks subtitle decision may run. Pure (Release122Test). */
object SubtitleStart {
    fun mayDecide(decided: Boolean, hasMemory: Boolean, gated: Boolean) = !decided && hasMemory && !gated

    /** The audio is ready to read its language: no audio, one selected, or none of it can play here. (selected, supported) per group. */
    fun audioSettled(audio: List<Pair<Boolean, Boolean>>) = audio.isEmpty() || audio.any { it.first } || audio.none { it.second }
}
