package me.proctor.shieldplayer.shots

import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.lifecycle.lifecycleScope
import com.github.takahirom.roborazzi.captureRoboImage
import me.proctor.shieldplayer.AppRoot
import me.proctor.shieldplayer.AppState
import me.proctor.shieldplayer.FirstRun
import me.proctor.shieldplayer.FirstRun.Step
import me.proctor.shieldplayer.Prefs
import me.proctor.shieldplayer.Screen
import me.proctor.shieldplayer.SetupCopy
import me.proctor.shieldplayer.ui.UiProbe
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * 1.39 first-run guide against its size and look targets (spec.md "1.39", design A2) on the 960 x 540 dp canvas, and
 * the flow end to end on a fresh install: Welcome, the sign-in hop and back, the made-up sign-in, Who's watching,
 * Extras, Done, then reopening from Settings. Each screen is captured to build/previews/firstrun.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w960dp-h540dp-land-xhdpi")
class FirstRunShotsTest {
    private val px = 2f
    private lateinit var a: ComponentActivity
    private lateinit var state: AppState

    private fun settle(ms: Long, done: () -> Boolean = { false }) {
        val end = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < end && !done()) { shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(40)); Thread.sleep(30) }
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun shot(name: String) {
        settle(800)
        val dir = File(System.getProperty("catseye.previews") ?: "build/previews/1.17").parentFile.resolve("firstrun").apply { mkdirs() }
        a.window.decorView.captureRoboImage(File(dir, "$name.png").absolutePath)
    }

    /** A2 targets for whatever step shows now. [buttons]: how many stacked choices (Skip counted apart). */
    private fun checkLayout(what: String, buttons: Int, skip: Boolean, stepLine: Boolean = true) {
        val col = UiProbe.boxes["guide_column"] ?: error("$what: no column; screen ${state.screen} step ${state.guide1.step}; boxes ${UiProbe.boxes.keys}")
        assertTrue("$what: column at most 720 dp (${col.width / px})", col.width <= 720 * px + 1)
        assertEquals("$what: centred", 960f, col.center.x, 2f)
        assertTrue("$what: inside the 30 dp top and bottom safe area (${col.top / px}..${col.bottom / px})", col.top >= 30 * px - 1 && col.bottom <= (540 - 30) * px + 1)
        val title = UiProbe.boxes["guide_title"]!!
        assertTrue("$what: title at most two lines at 28 sp (${title.height / px} dp)", title.height <= 2 * 34 * px + 2)
        if (stepLine) assertTrue("$what: step line", UiProbe.boxes["guide_stepline"] != null)
        var prev: androidx.compose.ui.geometry.Rect? = null
        for (i in 0 until buttons) {
            val b = UiProbe.boxes["guide_btn$i"] ?: error("$what: button $i missing")
            assertTrue("$what: button $i at least 200 dp wide (${b.width / px})", b.width / px >= 199.5f)
            assertTrue("$what: button $i 48 to 56 dp tall (${b.height / px})", b.height / px in 47.5f..56.5f)
            prev?.let { p -> assertEquals("$what: stacked 16 dp apart", 16f, (b.top - p.bottom) / px, 1.5f) }
            prev = b
        }
        if (skip) {
            val s = UiProbe.boxes["guide_skip"]!!
            assertTrue("$what: Skip is last", prev == null || s.top >= prev.bottom || s.left >= prev.right)
        }
    }

    private fun clearProbes() { UiProbe.boxes.clear(); UiProbe.focused.clear() }

    private fun pressKey(code: Int) {
        a.dispatchKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, code))
        a.dispatchKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_UP, code))
        settle(600)
    }

    private fun go(step: Step, path: FirstRun.Path = FirstRun.Path.MORE_TVS) {
        clearProbes()
        state.guide1.error = null; state.guide1.path = path; state.guide1.step = step; state.screen = Screen.FirstRun
        settle(1_000)
    }

    @Test fun guideFromAFreshInstallToHome() {
        UiProbe.on = true
        clearProbes()
        a = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        android.provider.Settings.Global.putFloat(a.contentResolver, android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 0f)
        Prefs.legacyInstall(a.applicationContext)
        state = AppState(a.applicationContext, a.lifecycleScope)
        a.setContent { AppRoot(state, a.window) }
        state.start()
        settle(4_000) { UiProbe.boxes["guide_btn0"] != null }

        // A1: a fresh install opens the guide, not the sign-in form.
        assertEquals(Screen.FirstRun, state.screen)
        settle(3_500) // the 3 s look for a hub (none on the test's network)
        checkLayout("welcome", 3, skip = false, stepLine = false)
        assertEquals("the first choice has focus", true, UiProbe.focused["pillbtn:${SetupCopy.ONLY_TV}"])
        val full = UiProbe.boxes["guide_screen"]!!
        assertEquals("full screen", 1920f, full.width, 1f)
        shot("welcome")

        // Every other step's layout, in turn (facts as on a setup TV with an empty hub).
        state.guide1.facts = FirstRun.Facts(joined = true, canMakePin = true, hubHasLogins = false, pinSet = true, priorityTvExists = false)
        go(Step.NAME); shot("name"); assertTrue("first name pill focused", UiProbe.focused.entries.any { it.key.startsWith("pillbtn:") && it.value })
        assertEquals("Step 2 of 10", FirstRun.stepLine(FirstRun.Path.MORE_TVS, state.guide1.facts, Step.NAME))
        go(Step.HOME_HUB); shot("home_hub"); checkLayout("home hub", 3, skip = true); assertEquals(true, UiProbe.focused["pillbtn:${SetupCopy.HUB_YES}"])
        // Review 1.39 M3: with "Not yet, show me how" open, the QR sits beside the choices and the column still fits.
        clearProbes(); state.guide1.step = Step.NAME; settle(300); state.guide1.step = Step.HOME_HUB; settle(600)
        state.guide1.howTo = true
        shot("home_hub_howto")
        assertTrue("the how-to is open", UiProbe.boxes["guide_qr"] != null)
        assertTrue("QR at least 160 dp (${UiProbe.boxes["guide_qr"]!!.width / px})", UiProbe.boxes["guide_qr"]!!.width / px >= 159.5f)
        checkLayout("home hub, how-to open", 3, skip = true)
        val qr = UiProbe.boxes["guide_howto_panel"]!!
        assertTrue("the how-to inside the column's bottom safe line (${qr.bottom / px})", qr.bottom <= (540 - 30) * px + 1)
        state.guide1.howTo = false
        go(Step.JOIN); shot("join"); checkLayout("join", 2, skip = true)
        val code = UiProbe.boxes["guide_code"]!!
        assertEquals("eight 56 dp boxes, 8 dp apart, 24 dp between groups", (8 * 56 + 6 * 8 + 24).toFloat(), code.width / px, 2f)
        assertEquals("boxes 72 dp tall", 72f, code.height / px, 1f)
        // An address that isn't on the home network is refused before anything is sent, and the code stays typed (F11).
        state.guide1.hubUrl = "203.0.113.5:8765"; state.guide1.code = "1234 5678"
        state.guideJoin(); settle(3_000) { state.guide1.error != null }
        assertEquals(SetupCopy.NOT_HOME, state.guide1.error)
        assertEquals("1234 5678", state.guide1.code)
        settle(600); shot("join_error")
        go(Step.PIN); shot("pin"); checkLayout("pin", 1, skip = true); assertEquals("PIN field focused", true, UiProbe.focused.entries.none { it.key.startsWith("pillbtn:") && it.value })
        go(Step.LOGINS); shot("logins"); checkLayout("logins", 1, skip = true)
        // Review 1.39 L7: the form open (two rows and the PIN), measured too.
        pressKey(android.view.KeyEvent.KEYCODE_DPAD_CENTER); shot("logins_form")
        checkLayout("logins, form open", 1, skip = true)
        go(Step.MAIN_TV); shot("main_tv"); checkLayout("main tv", 2, skip = true)

        // The only-TV path: Welcome, the sign-in screen, and Back returns to the guide.
        state.guide1.history.clear(); go(Step.WELCOME, FirstRun.Path.UNDECIDED)
        state.guide1.path = FirstRun.Path.ONLY_TV; state.guideNext(); settle(1_500) { state.screen == Screen.Login }
        assertEquals(Screen.Login, state.screen)
        assertTrue(state.guideBackFromSignIn()); settle(800)
        assertEquals(Screen.FirstRun, state.screen); assertEquals(Step.WELCOME, state.guide1.step)
        state.guide1.path = FirstRun.Path.ONLY_TV; state.guideNext(); settle(1_500) { state.screen == Screen.Login }
        clearProbes(); shot("signin")
        // F12: Down from Password lands on Sign in.
        assertTrue("sign in button shows", UiProbe.boxes["login_signin"] != null)
        // Signing in (the made-up catalog) brings the guide back at Who's watching, step 3 of 6.
        state.signIn("demo-public", "demo", "demo")
        settle(60_000) { state.screen == Screen.FirstRun && state.guide1.step == Step.WHO }
        assertEquals(Step.WHO, state.guide1.step)
        clearProbes(); settle(1_000)
        shot("who"); checkLayout("who", 2, skip = true); assertEquals("Step 3 of 6", FirstRun.stepLine(state.guide1.path, state.guide1.facts, Step.WHO))
        // 1.45: Bring your favorites, once. Skipped here (BringShotsTest walks through it).
        clearProbes(); state.guideNext(); settle(2_000) { state.guide1.step == Step.FAVORITES }
        settle(1_000)
        assertEquals(Step.FAVORITES, state.guide1.step)
        shot("favorites"); checkLayout("favorites", 3, skip = true); assertEquals("Step 4 of 6", FirstRun.stepLine(state.guide1.path, state.guide1.facts, Step.FAVORITES))
        assertEquals(true, UiProbe.focused["pillbtn:${me.proctor.shieldplayer.BringCopy.PHONE}"])
        clearProbes(); state.guideNext(skip = true); settle(2_000) { state.guide1.step == Step.EXTRAS }
        assertTrue("nothing of it is left", state.bring == null); assertTrue(Prefs.favoritesAsked(a.applicationContext))
        settle(1_000)
        assertEquals(Step.EXTRAS, state.guide1.step)
        shot("extras"); checkLayout("extras", 1, skip = true); assertEquals("Next has focus", true, UiProbe.focused["pillbtn:${SetupCopy.NEXT}"])
        // 1.46: a new install follows no teams and has betting off until it's picked.
        assertEquals(emptyList<String>(), me.proctor.shieldplayer.sync.Teams.selected(state.sync.store))
        assertEquals(me.proctor.shieldplayer.game.Betting.OFF, state.betting)
        clearProbes(); state.guideNext(); settle(2_000) { state.guide1.step == Step.BETTING }
        settle(1_000)
        shot("betting"); checkLayout("betting", 2, skip = true); assertEquals("Step 6 of 6", FirstRun.stepLine(state.guide1.path, state.guide1.facts, Step.BETTING))
        assertEquals("No has focus", true, UiProbe.focused["pillbtn:${SetupCopy.NO}"])
        // Just the lines, then Back: the question is still there with its count; then Skip keeps what was picked.
        pressKey(android.view.KeyEvent.KEYCODE_DPAD_DOWN); pressKey(android.view.KeyEvent.KEYCODE_DPAD_CENTER)
        settle(2_000) { state.guide1.step == Step.DONE }
        assertEquals(Step.DONE, state.guide1.step)
        assertEquals(me.proctor.shieldplayer.game.Betting.LINES, Prefs.betting(a.applicationContext))
        assertTrue(state.guideBack()); settle(600); assertEquals(Step.BETTING, state.guide1.step)
        clearProbes(); state.guideNext(skip = true); settle(2_000) { state.guide1.step == Step.DONE }
        assertEquals(me.proctor.shieldplayer.game.Betting.LINES, state.betting)
        settle(1_000)
        shot("done"); checkLayout("done", 2, skip = false, stepLine = false)
        state.guideFinish(); settle(2_000) { state.screen is Screen.Browse }
        assertTrue(state.screen is Screen.Browse)
        assertTrue(Prefs.firstRunDone(a.applicationContext))

        // Reopened from Settings: nothing cleared, no Look around first, and Back on its first screen goes back to Settings.
        state.screen = Screen.Settings; settle(1_000)
        clearProbes(); state.openGuide(moreTvs = false); shot("reopened")
        assertEquals(Screen.FirstRun, state.screen)
        assertTrue("still signed in", state.creds != null)
        assertTrue("no Look around first when reopened", UiProbe.boxes["guide_btn2"] == null)
        // Second opinion Q3-1, Q3-2: a sign-in or profile pick in flight is let go when the guide is left.
        state.guide1.awaitingSignIn = true; state.guide1.awaitingProfiles = true
        assertTrue(state.guideBack()); settle(800)
        assertEquals(Screen.Settings, state.screen)
        assertTrue(!state.guide1.awaitingSignIn && !state.guide1.awaitingProfiles)
        // Q2-1: a sign-in that worked leaves nothing typed behind for the form.
        assertEquals(null, state.lastTyped)
        // 1.46: answered once, never asked again, also in a reopened guide.
        assertTrue(!Prefs.bettingAsk(a.applicationContext)); assertTrue(!state.guide1.facts.askBetting)
        // Set up more TVs opens at the hub step.
        state.openGuide(moreTvs = true); settle(1_000)
        assertEquals(Step.HOME_HUB, state.guide1.step)

        // Review 1.39 L7: Found your hub (one hub answered; its address refuses, so no fingerprint), measured.
        state.guide1.reopened = false; state.guide1.history.clear(); state.guide1.rejected.clear()
        state.sync.discovered.value = listOf(me.proctor.shieldplayer.sync.SyncManager.Found("Cats Eye hub", "http://127.0.0.1:9", null, null))
        go(Step.WELCOME, FirstRun.Path.UNDECIDED); settle(4_000) { UiProbe.boxes["guide_btn0"] != null }
        shot("found_hub")
        checkLayout("found your hub", 3, skip = false, stepLine = false)
        assertEquals(true, UiProbe.focused["pillbtn:${SetupCopy.JOIN_IT}"])
        // That's not mine: the hub is never picked for this person later.
        state.guide1.rejected.add("http://127.0.0.1:9")
        state.guide1.hubUrl = ""; go(Step.JOIN); shot("join_after_not_mine")
        assertEquals("", state.guide1.hubUrl)
        state.sync.discovered.value = emptyList()

        // Review 1.39 L7, M1: the sign-in screen's hub error with its next step, inside the screen.
        clearProbes(); state.hubSignInErr = SetupCopy.NO_LOGINS; state.screen = Screen.Login; shot("signin_hub_error")
        val err = UiProbe.boxes["login_huberr"]!!
        assertTrue("the hub error ends above the bottom safe line (${err.bottom / px})", err.bottom <= (540 - 30) * px + 1)
        assertTrue("Try again has focus", UiProbe.focused["pillbtn:${SetupCopy.TRY_AGAIN}"] == true)
    }
}
