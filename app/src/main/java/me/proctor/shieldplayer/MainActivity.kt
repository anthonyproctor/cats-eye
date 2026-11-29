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

class MainActivity : ComponentActivity() {
    private lateinit var state: AppState

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Once for the whole app: Media3 never logs (stream URLs can carry a login).
        androidx.media3.common.util.Log.setLogLevel(androidx.media3.common.util.Log.LOG_LEVEL_OFF)
        me.proctor.shieldplayer.ui.KeyboardMode.system = Prefs.systemKeyboard(this)
        state = AppState(applicationContext, lifecycleScope)
        state.start()
        handleSearch(intent)
        setContent { AppRoot(state, window) }
    }

    override fun onStop() { super.onStop(); state.markActive() }

    // 1.12: a notification tap leaves a reminder key in PendingTune; let the reminder host pick it up.
    override fun onResume() { super.onResume(); me.proctor.shieldplayer.ui.ReminderUi.tapped++ }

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
    val t = Themes.of(state.themeId).let { base -> state.customConfig?.accent?.let { base.copy(accent = androidx.compose.ui.graphics.Color(it)) } ?: base }
    CompositionLocalProvider(LocalAppTheme provides t) {
        MaterialTheme(colorScheme = darkColorScheme(primary = t.accent, background = t.backgroundSolid, surface = t.backgroundSolid)) {
            Backdrop(
                Modifier.onPreviewKeyEvent { ev ->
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
                        when {
                            state.light -> EnterTransition.None togetherWith ExitTransition.None
                            // Poster to detail: the page grows out of the card.
                            targetState is Screen.MovieDetail || targetState is Screen.ShowDetail ->
                                (androidx.compose.animation.scaleIn(tween(260), initialScale = 0.88f) + fadeIn(tween(220))) togetherWith fadeOut(tween(160))
                            else -> fadeIn(tween(180)) togetherWith fadeOut(tween(120))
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
                        Screen.ClassicLive -> me.proctor.shieldplayer.ui.ClassicLiveScreen(state)
                        is Screen.MovieDetail -> MovieDetailScreen(state, s.movie, s.returnTo)
                        is Screen.ShowDetail -> ShowDetailScreen(state, s.show, s.returnTo)
                        is Screen.Player -> PlayerScreen(state, s)
                        is Screen.VodPlayer -> VodPlayerScreen(state, s)
                        is Screen.Multiview -> me.proctor.shieldplayer.ui.MultiviewScreen(state, s)
                    }
                }
                if (state.profileSwitcher) me.proctor.shieldplayer.ui.ProfileSwitcher(state)
                state.inviteOffer?.let { o -> me.proctor.shieldplayer.ui.InvitePrompt(o.hubName, o.fingerprint, state.inviteCode) { ok -> state.answerInvite(ok) } }
                if (state.shareLoginsAsk) me.proctor.shieldplayer.ui.ShareLoginsPrompt { share -> state.answerShareLogins(share) }
                state.reportUrl?.let { url -> me.proctor.shieldplayer.ui.ReportOverlay(url) { state.closeReport() } }
                me.proctor.shieldplayer.ui.ReminderHost(state)
            }
        }
    }
}
