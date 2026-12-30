@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package me.proctor.shieldplayer

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.darkColorScheme
import me.proctor.shieldplayer.ui.Backdrop
import me.proctor.shieldplayer.ui.BrowseScreen
import me.proctor.shieldplayer.ui.GuideScreen
import me.proctor.shieldplayer.ui.MovieDetailScreen
import me.proctor.shieldplayer.ui.ShowDetailScreen
import me.proctor.shieldplayer.ui.VodPlayerScreen
import me.proctor.shieldplayer.ui.LoadingScreen
import me.proctor.shieldplayer.ui.LocalAppTheme
import me.proctor.shieldplayer.ui.LoginScreen
import me.proctor.shieldplayer.ui.PlayerScreen
import me.proctor.shieldplayer.ui.SearchScreen
import me.proctor.shieldplayer.ui.SettingsScreen
import me.proctor.shieldplayer.ui.Themes

private val MOVES = setOf(Key.DirectionUp, Key.DirectionDown, Key.DirectionLeft, Key.DirectionRight, Key.Back)

class MainActivity : ComponentActivity() {
    private lateinit var state: AppState

    // 1.37: in a preview process the activity's own files and settings go to the preview folders too.
    override fun attachBaseContext(newBase: android.content.Context) {
        super.attachBaseContext(if (me.proctor.shieldplayer.preview.Preview.active) me.proctor.shieldplayer.preview.PreviewContext(newBase, newBase.applicationContext) else newBase)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Once for the whole app: Media3 never logs (stream URLs can carry a login).
        androidx.media3.common.util.Log.setLogLevel(androidx.media3.common.util.Log.LOG_LEVEL_OFF)
        DemoMode.startHooks(this) // 1.40: debug builds only (the release stub does nothing)
        me.proctor.shieldplayer.ui.KeyboardMode.system = Prefs.systemKeyboard(this)
        ProblemLog.init(applicationContext) // 1.22: the private problem log (crash hook included)
        CardArt.init(applicationContext) // 1.22.2: which titles have landscape art (read off the main thread)
        val me = java.lang.ref.WeakReference(this)
        ProblemLog.Now.mode = { ProblemLog.modeLabel(me.get()) }
        state = AppState(applicationContext, lifecycleScope)
        Images.configure(applicationContext) // 1.21: the decoded-art cache sized for this device (after Light mode is known)
        state.start()
        handleSearch(intent)
        handleHomeLink(intent)
        setContent { AppRoot(state, window) }
        // 1.22: the problem log names the screen; item 7b: a held display mode goes back when the viewer navigates
        // away from the title (to the rows, Home, Live, Guide ...), never as the video closes.
        lifecycleScope.launch {
            var prev: Screen? = null
            androidx.compose.runtime.snapshotFlow { state.screen }.collect { s ->
                // Review 1.22 B-S6: the guide's "Your channels" is kept from the guide to a channel and back.
                if ((s is Screen.Guide || s is Screen.Browse) && prev !is Screen.Player) state.refreshGuidePicks() // Browse: Guide as Home
                val wasPrev = prev
                prev = s
                ProblemLog.Now.screen = DisplayHold.name(s)
                // 1.22.2: a Navigation entry for every tab switch and screen open: from the key (pressed within the last
                // 3 s) to the new screen's first drawn frame, so living room numbers can be read later (problem_log.py).
                if (wasPrev != null && s !is Screen.Player && s !is Screen.VodPlayer) NavTiming.measure(this@MainActivity, DisplayHold.name(s), wasPrev, s)
                // Review 1.22.2 B-N3: nothing is built ahead while a player starts.
                if (s is Screen.Player || s is Screen.VodPlayer) state.cancelPrewarm()
                if (s !is Screen.VodPlayer && s !is Screen.Player) { ProblemLog.Now.title = ""; ProblemLog.Now.format = "" }
                DisplayHold.onScreen(this@MainActivity, s)
            }
        }
        // 1.21 cold start: "first usable screen" is the frame after the saved catalog opens (Home with its rows) or the
        // sign-in screen shows. The system logs it as "Fully drawn" (tools/cold_start.py measures it).
        lifecycleScope.launch {
            androidx.compose.runtime.snapshotFlow { state.startupInfo != null || state.screen == Screen.Login || state.screen == Screen.FirstRun }.first { it }
            android.view.Choreographer.getInstance().postFrameCallback { window.decorView.post { runCatching { reportFullyDrawn() } } }
            // 1.51: Google Drive, where it's on, waits for Home itself.
            androidx.compose.runtime.snapshotFlow { state.screen is Screen.Browse && state.startupInfo != null }.first { it }
            android.view.Choreographer.getInstance().postFrameCallback { window.decorView.post { state.sync.cloudPace.homeDrawn() } }
        }
    }

    // Review 1.22 B-S7: back on screen (the TV woke, the Wi-Fi with it): pictures that failed on the network try again.
    override fun onStart() { super.onStart(); Images.networkBack(); if (::state.isInitialized) { state.checkUpdates(); state.sync.cloudPace.front(true) } } // 1.24: a TV left on for days still finds an update (at most one check a day)

    override fun onStop() {
        super.onStop(); state.markActive(); state.sync.cloudPace.front(false)
        // 1.22 item 7b: the app leaving the screen puts the TV back at once (a held mode included).
        DisplayModeMatcher.restore(this, now = true, why = "app went to the background")
    }

    // 1.21 (cheap boxes): give back decoded art when the system says memory is short; it reloads from the disk cache.
    override fun onTrimMemory(level: Int) { super.onTrimMemory(level); Images.onTrimMemory(level) }
    @Deprecated("Deprecated in Java")
    override fun onLowMemory() { @Suppress("DEPRECATION") super.onLowMemory(); Images.onTrimMemory(80) }

    // Living room 1.17 #4: Menu on an episode did nothing on the Shield. Log only that the Menu key arrived (a key
    // code, nothing else) so a device test can tell "never delivered" from "delivered and not handled".
    @android.annotation.SuppressLint("RestrictedApi") // Activity's own public method; androidx marks its copy as internal
    override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean {
        // 1.22.2: the Navigation timing starts at the key-up (tabs and cards act on it), so a long OK hold isn't counted.
        if (event.action == android.view.KeyEvent.ACTION_UP) NavTiming.lastKeyUp = event.eventTime
        me.proctor.shieldplayer.ui.looks.RemoteIdle.count(event)
        if (event.keyCode == android.view.KeyEvent.KEYCODE_MENU && event.action == android.view.KeyEvent.ACTION_DOWN && event.repeatCount == 0)
            android.util.Log.i("CatsEye", "Menu key")
        return super.dispatchKeyEvent(event)
    }

    // 1.12: a notification tap leaves a reminder key in PendingTune; let the reminder host pick it up.
    // 1.34 review S1: the app's own front and back, for every screen. GameData.foreground was kept only by the Game
    // Companion and Sports Now (TrackForeground), so Live's schedule ticks and the Fantasy polls ran on behind the TV.
    // Re-review N6: the flag is set before anything resumed can tick, then one fantasy read goes at once.
    override fun onResume() { AppForeground.resumed(); super.onResume(); me.proctor.shieldplayer.ui.ReminderUi.tapped++; if (::state.isInitialized) { state.fantasyResumed(); state.guide.check(); state.sportsBack() } }
    override fun onPause() { super.onPause(); AppForeground.paused() }

    // 1.12 picture-in-picture: overlays hide in the small window; Home during live TV can open one (a setting).
    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: android.content.res.Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        Pip.inPip = isInPictureInPictureMode
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        val a = Pip.liveAspect ?: return
        if (state.screen is Screen.Player && LivePrefs.autoPip(this)) Pip.enter(this, a.first, a.second)
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        handleSearch(intent)
        handleHomeLink(intent)
    }

    /** 1.27: a Play Next entry on the home screen (our own catseye://play link): play that title. */
    private fun handleHomeLink(i: android.content.Intent?) {
        if (i?.action != android.content.Intent.ACTION_VIEW) return
        WatchNextPlan.parse(i.dataString)?.let { state.playFromHome(it) }
    }

    /** A search handed over by the system (SEARCH intent): open Search with the query filled in. */
    private fun handleSearch(i: android.content.Intent?) {
        if (i?.action != android.content.Intent.ACTION_SEARCH) return
        val q = i.getStringExtra(android.app.SearchManager.QUERY)?.trim()?.takeIf { it.isNotEmpty() } ?: return
        state.searchFromSystem(q)
    }
}

@Composable
fun AppRoot(state: AppState, window: android.view.Window) {
    // The custom setup file can override the accent color.
    // 1.17: the Look's palette (and the viewer's accent) unless a classic layout is in use.
    val base0 = if (state.lookActive) me.proctor.shieldplayer.ui.looks.LookThemes.of(state.look, state.accent) else Themes.of(state.themeId)
    val t = base0.let { base -> state.customConfig?.accent?.let { base.copy(accent = androidx.compose.ui.graphics.Color(it)) } ?: base }
    CompositionLocalProvider(LocalAppTheme provides t, me.proctor.shieldplayer.ui.LocalHintsVisible provides state.hintsVisible, me.proctor.shieldplayer.ui.LocalAppLight provides state.light,
        me.proctor.shieldplayer.ui.LocalUiSize provides me.proctor.shieldplayer.ui.UiSizes.of(state.uiSize),
        androidx.compose.ui.platform.LocalViewConfiguration provides androidx.compose.ui.platform.LocalViewConfiguration.current.let { base -> val z = state.uiSize; androidx.compose.runtime.remember(base, z) { me.proctor.shieldplayer.ui.tvViewConfiguration(base, z) } }) {
        MaterialTheme(colorScheme = darkColorScheme(primary = t.accent, background = t.backgroundSolid, surface = t.backgroundSolid)) {
            Backdrop(
                Modifier.onPreviewKeyEvent { ev ->
                    if (ev.type == KeyEventType.KeyDown) me.proctor.shieldplayer.ui.looks.RemoteIdle.lastKeyMs = System.currentTimeMillis()
                    // 1.43: moving to another game while one's channel is being looked up drops that game's choice.
                    if (ev.type == KeyEventType.KeyDown && ev.key in MOVES) state.remoteMoved()
                    me.proctor.shieldplayer.ui.looks.RemoteIdle.keyHeld = ev.type == KeyEventType.KeyDown && ev.nativeKeyEvent.repeatCount > 0
                    val ok = ev.key == Key.DirectionCenter || ev.key == Key.Enter || ev.key == Key.NumPadEnter
                    if (ok && ev.type == KeyEventType.KeyUp) {
                        // Let the key-up reach the card first, then open the menu.
                        state.takeAfterOkUp()?.let { action -> window.decorView.post(action) }
                    }
                    false
                }
            ) {
                AnimatedContent(
                    targetState = state.screen,
                    contentKey = { if (it is Screen.Browse) "browse:${it.tab}" else it::class },
                    // Light mode: no cross-fade between screens.
                    transitionSpec = {
                        // 1.18 (living room "black blip"): no screen change dips through black. Into or out of a player
                        // is a straight cut (the player shows the title's art until its first picture; the screen you
                        // came back to is there at once). Elsewhere the new screen fades in OVER the old one, which
                        // stays fully drawn underneath until the fade ends, instead of both fading over black.
                        when (me.proctor.shieldplayer.ScreenSwap.of(initialState, targetState, state.light)) {
                            me.proctor.shieldplayer.ScreenSwap.Kind.CUT -> EnterTransition.None togetherWith ExitTransition.None
                            me.proctor.shieldplayer.ScreenSwap.Kind.GROW ->
                                (androidx.compose.animation.scaleIn(tween(260), initialScale = 0.88f) + fadeIn(tween(220))) togetherWith ExitTransition.KeepUntilTransitionsFinished
                            me.proctor.shieldplayer.ScreenSwap.Kind.FADE_OVER -> fadeIn(tween(180)) togetherWith ExitTransition.KeepUntilTransitionsFinished
                        }
                    },
                    label = "screen",
                ) { s ->
                    when (s) {
                        Screen.Loading -> LoadingScreen(state)
                        Screen.Login -> LoginScreen(state)
                        is Screen.Browse -> BrowseScreen(state, s.tab)
                        is Screen.Guide -> GuideScreen(state, s)
                        Screen.Search -> SearchScreen(state)
                        Screen.Settings -> SettingsScreen(state)
                        Screen.Profiles -> me.proctor.shieldplayer.ui.ProfilesScreen(state)
                        Screen.FirstRun -> me.proctor.shieldplayer.ui.FirstRunScreen(state)
                        Screen.BringFavorites -> me.proctor.shieldplayer.ui.BringFavoritesScreen(state)
                        is Screen.MovieDetail -> MovieDetailScreen(state, s.movie, s.returnTo)
                        is Screen.ShowDetail -> ShowDetailScreen(state, s.show, s.returnTo)
                        is Screen.Player -> PlayerScreen(state, s)
                        is Screen.VodPlayer -> VodPlayerScreen(state, s)
                        is Screen.League -> me.proctor.shieldplayer.ui.LeagueScreen(state, s)
                        is Screen.Fantasy -> me.proctor.shieldplayer.ui.FantasyScreen(state, s)
                        is Screen.Game -> me.proctor.shieldplayer.ui.GameScreen(state, s)
                    }
                }
                // 1.37: the preview pill, on every screen but the two players (spec "1.37").
                if (me.proctor.shieldplayer.preview.Preview.active && state.screen !is Screen.Player && state.screen !is Screen.VodPlayer)
                    me.proctor.shieldplayer.ui.PreviewPill(Modifier.align(androidx.compose.ui.Alignment.TopEnd))
                if (state.profileSwitcher) me.proctor.shieldplayer.ui.ProfileSwitcher(state)
                state.joinAsk?.let { a -> me.proctor.shieldplayer.ui.JoinProfilePrompt(a.plan.ambiguous, a.names, onLater = { state.decideJoinLater() }) { state.answerJoin(it) } }
                me.proctor.shieldplayer.ui.GoogleDriveScreens(state)
                state.inviteOffer?.let { o -> me.proctor.shieldplayer.ui.InvitePrompt(o.hubName, o.fingerprint, state.inviteCode) { ok -> state.answerInvite(ok) } }
                state.leftoverAsk?.let { a -> me.proctor.shieldplayer.ui.LeftoversPrompt(a.name) { add -> state.answerLeftovers(add) } }
                if (state.shareLoginsAsk) me.proctor.shieldplayer.ui.ShareLoginsPrompt { share -> state.answerShareLogins(share) }
                state.reportUrl?.let { url -> me.proctor.shieldplayer.ui.ReportOverlay(url) { state.closeReport() } }
                state.pregameAsk?.let { me.proctor.shieldplayer.ui.PregamePrompt(it) { go -> state.answerPregame(go) } }
                me.proctor.shieldplayer.ui.ReminderHost(state)
            }
        }
    }
}

/**
 * 1.22.2: times a navigation from the remote key to the new screen's first frame and writes one Navigation entry
 * ("Movies in 182 ms (rows kept)"). The frame is the one after the screen state changed: a frame callback runs at its
 * start, and a post from there runs once that frame has been drawn.
 */
object NavTiming {
    @Volatile var lastKeyUp = 0L

    fun measure(a: android.app.Activity, name: String, from: Screen, to: Screen) {
        val now = android.os.SystemClock.uptimeMillis()
        val t0 = lastKeyUp.takeIf { it > 0 && now - it in 0..3_000 } ?: now
        val builds0 = RowsStats.misses; val served0 = RowsStats.served
        // Review A-N4: only the four tabs build rows; Sports Now and the pages say nothing about rows.
        val rowsTab = (to as? Screen.Browse)?.tab?.takeIf { it in Tab.nav } != null
        android.view.Choreographer.getInstance().postFrameCallback {
            a.window.decorView.post {
                val ms = android.os.SystemClock.uptimeMillis() - t0
                // Recheck N6: kept, kept but out of date (rebuilt in the background), or built for this frame.
                val how = if (!rowsTab) "" else if (RowsStats.misses != builds0) " (rows built in ${RowsStats.lastBuildMs} ms)"
                    else if (RowsStats.served != served0) " (rows rebuilt in the background)" else " (rows kept)"
                // Review A-S2: "from …" goes in the line, not the title (the title field is a programme's name).
                ProblemLog.add(ProblemLog.Kind.NAVIGATION, "$name in $ms ms$how, from ${DisplayHold.name(from)}", title = "")
            }
        }
    }
}

/** 1.34 review S1: whether the app is in front, for every periodic job that asks [me.proctor.shieldplayer.game.GameData.foreground]. */
object AppForeground {
    fun resumed() { me.proctor.shieldplayer.game.GameData.foreground = true }
    fun paused() { me.proctor.shieldplayer.game.GameData.foreground = false }
}
