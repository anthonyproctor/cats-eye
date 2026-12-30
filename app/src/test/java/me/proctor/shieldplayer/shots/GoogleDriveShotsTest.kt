package me.proctor.shieldplayer.shots

import android.view.KeyEvent
import kotlinx.coroutines.flow.MutableStateFlow
import me.proctor.shieldplayer.PinHash
import me.proctor.shieldplayer.SettingsMenu
import me.proctor.shieldplayer.Screen
import me.proctor.shieldplayer.cloud.CloudAct
import me.proctor.shieldplayer.cloud.CloudBuild
import me.proctor.shieldplayer.cloud.CloudCopy
import me.proctor.shieldplayer.cloud.CloudFiles
import me.proctor.shieldplayer.cloud.CloudSetup
import me.proctor.shieldplayer.cloud.CloudSetup.Step
import me.proctor.shieldplayer.cloud.CloudState
import me.proctor.shieldplayer.cloud.CloudSync
import me.proctor.shieldplayer.cloud.CopyPerson
import me.proctor.shieldplayer.cloud.FakeDrive
import me.proctor.shieldplayer.cloud.FakeFolder
import me.proctor.shieldplayer.cloud.FakeGoogle
import me.proctor.shieldplayer.cloud.GoogleSignIn
import me.proctor.shieldplayer.sync.Profile
import me.proctor.shieldplayer.sync.Profiles
import me.proctor.shieldplayer.sync.SyncManager
import me.proctor.shieldplayer.ui.UiProbe
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** 1.51: Google Drive's screens with the remote, and a picture of every one, at normal text and at twice the size. Google is [FakeGoogle], on this machine. Pictures: previews/google. */
abstract class GoogleShots {
    protected val g = FakeGoogle(); protected lateinit var h: ShotHarness
    protected val DOWN = KeyEvent.KEYCODE_DPAD_DOWN; protected val RIGHT = KeyEvent.KEYCODE_DPAD_RIGHT; protected val OK = KeyEvent.KEYCODE_DPAD_CENTER; protected val BACK = KeyEvent.KEYCODE_BACK
    @Before fun fresh() { SyncManager.Companion::class.java.enclosingClass.getDeclaredField("instance").apply { isAccessible = true }.set(null, null); UiProbe.boxes.clear(); UiProbe.focused.clear(); UiProbe.values.clear() }
    @After fun off() { CloudBuild.pretend = null; g.close(); if (::h.isInitialized) h.close() }

    protected fun open(vararg people: String) {
        CloudBuild.pretend = CloudBuild.Pretend(FakeGoogle.ID, FakeGoogle.SECRET, g.url); h = ShotHarness()
        val p = Profiles(h.state.sync.store); p.list().firstOrNull()?.let { p.rename(it.id, people.firstOrNull() ?: it.name) }; people.drop(1).forEach { p.add(it) }; h.state.refreshProfiles(); h.state.sync.cloudPace.homeDrawn(); h.step(500)
    }
    protected fun section() { SettingsMenu.openOn = SettingsMenu.Section.HUB; h.state.screen = Screen.Settings; h.step(1_500) }
    /** Whether a control has the remote. The buttons of Settings are asked by what they say: one can change under the remote without losing it. */
    protected fun on(name: String): Boolean = CloudAct.entries.firstOrNull { "google:${it.name}" == name }?.let { a -> h.nodes().any { n ->
        n.config.getOrElseNullable(androidx.compose.ui.semantics.SemanticsProperties.Focused) { null } == true && n.config.getOrElseNullable(androidx.compose.ui.semantics.SemanticsProperties.ContentDescription) { null }.orEmpty().any { it == a.label } } && windows().size == 1 } ?: (UiProbe.focused[name] == true)
    /** From the menu to the first of Google Drive's buttons, by Down alone. */
    protected fun reach(a: CloudAct) { var rights = 0; while (UiProbe.focused.none { (k, v) -> v && k.startsWith("pillbtn:") } && rights < 3) { rights++; h.key(RIGHT); h.step(600) }; for (i in 0 until 8) { if (on("google:$a") || on("sync:setup") || on("pillbtn:Open setup page on a laptop")) break; h.key(KeyEvent.KEYCODE_DPAD_UP) }; for (i in 0 until 14) { if (on("google:$a")) break; h.key(DOWN) }; if (!on("google:$a")) shot("lost"); assertTrue("reached $a: ${UiProbe.focused.filterValues { it }.keys}, ${UiProbe.boxes.keys.filter { "google" in it }}, on ${h.state.screen}", on("google:$a")) }
    protected fun wait(what: String, ms: Long = 30_000, f: () -> Boolean) { h.step(ms, f); assertTrue("never: $what, at ${h.state.google.step}", f()); h.step(500) }
    protected fun press(code: Int) = h.keyTop(code)

    protected fun shot(name: String) {
        h.step(700); val b = android.graphics.Bitmap.createBitmap(1920, 1080, android.graphics.Bitmap.Config.ARGB_8888); val c = android.graphics.Canvas(b); windows().forEach { it.draw(c) }
        val dir = File(File(System.getProperty("catseye.previews") ?: "build/previews/1.17").parentFile, "google").apply { mkdirs() }; File(dir, "$name.png").outputStream().use { b.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
    }
    protected fun up(s: Step?) { CloudSetup::class.java.getDeclaredMethod("setStep", Step::class.java).apply { isAccessible = true }.invoke(h.state.google, s) }
    protected fun line(s: String?) { CloudSetup::class.java.getDeclaredField("stepLine").apply { isAccessible = true }.set(h.state.google, s) }
}

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w960dp-h540dp-land-xhdpi")
class GoogleDriveFlowTest : GoogleShots() {
    @Test fun anOrdinaryBuildShowsNothingAtAll() {
        h = ShotHarness(); section(); assertTrue(UiProbe.boxes.containsKey("streams_section")); assertFalse(UiProbe.boxes.containsKey("google")); assertTrue(h.texts().none { "Google" in it }); shot("0_public_build")
        h.state.google.setUp(); h.step(400); assertNull(h.state.google.step); assertNull(h.state.sync.cloud)
    }

    /** On, used, off, on again, deleted. Every press with the remote; Back leaves one step each time. */
    @Test fun fromOffToOnToDeleted() {
        open("Sam", "Riley"); section(); reach(CloudAct.SET_UP); shot("flow_1_off")
        h.key(OK); wait("what it does") { on("google:side0") }; shot("flow_2_intro"); press(BACK); wait("back in Settings, on the button") { h.state.google.step == null && on("google:SET_UP") }
        g.allowed = false; h.key(OK); wait("intro") { on("google:side0") }; press(OK); wait("the code") { on("google:cancel") }; shot("flow_3_code"); press(BACK); wait("cancelled") { h.state.google.step == null && on("google:SET_UP") }
        assertNull("nothing kept", h.state.sync.cloud); assertTrue(g.files.isEmpty()); h.step(6_000); val n = g.asked.size; h.step(6_000); assertEquals("nothing asked any more", n, g.asked.size)
        h.key(OK); wait("intro") { on("google:side0") }; press(OK); wait("the code") { on("google:cancel") }; g.say("token", FakeGoogle.DENIED); wait("No on the phone") { h.state.google.step is Step.Trouble }; shot("flow_4_no")
        g.allowed = true; press(OK); wait("connected", 60_000) { h.state.google.step is Step.Connected }; shot("flow_5_connected"); assertEquals(CloudState.ON, h.state.sync.cloud!!.status.value.state); assertTrue(g.files.size >= 2)
        press(OK); wait("Settings says so") { h.state.google.step == null && on("google:SYNC_NOW") }; assertTrue("${h.texts()}", h.texts().any { it.startsWith("Up to date") } && h.texts().any { "samandriley@example.com" in it }); shot("flow_6_on")
        val asked = g.asked.size; h.key(OK); wait("asked again") { g.asked.size > asked }; assertTrue(on("google:SYNC_NOW"))
        h.key(RIGHT); assertTrue(on("google:TURN_OFF")); h.key(OK); wait("asks") { on("google:no") }; shot("flow_7_ask_off"); press(BACK); wait("kept") { h.state.google.step == null }; assertNotNull(h.state.sync.cloud)
        h.step(400); h.key(RIGHT); h.key(OK); wait("asks") { on("google:no") }; press(RIGHT); assertTrue(on("google:yes")); press(OK); wait("off") { h.state.google.step == null && h.state.sync.cloud == null }; wait("still on a button") { on("google:SET_UP") }; assertNull(h.state.sync.cloudVault.get(GoogleSignIn.REFRESH))
        // The same account again: nothing to ask.
        h.key(OK); wait("intro") { on("google:side0") }; press(OK); wait("connected again", 60_000) { h.state.google.step is Step.Connected }; assertFalse("it was there already", (h.state.google.step as Step.Connected).made); press(BACK); wait("Settings") { on("google:SYNC_NOW") }
        h.key(DOWN); if (!on("google:DELETE")) { h.key(RIGHT); h.key(RIGHT) }; assertTrue(on("google:DELETE")); h.key(OK); wait("asks") { on("google:no") }; shot("flow_8_ask_delete"); press(RIGHT); press(OK); wait("deleted") { h.state.google.step == Step.Deleted }; shot("flow_9_deleted")
        assertEquals("only the word for the other TVs", 1, g.files.size); press(OK); wait("off") { on("google:SET_UP") }; assertNull(h.state.sync.cloud)
    }

    /** One of the household's PINs first, before Set up and before Delete. */
    @Test fun aPinComesFirst() {
        open("Sam", "Riley"); val riley = h.state.profiles.first { it.name == "Riley" }; Profiles(h.state.sync.store).setPin(riley.id, PinHash.hash("1111", riley.id)); h.state.refreshProfiles(); section(); reach(CloudAct.SET_UP); h.key(OK)
        wait("the pad") { h.state.google.step is Step.Pin }; shot("pin_first"); repeat(4) { press(OK) }; wait("then what it does") { h.state.google.step is Step.Intro }
        h.state.google.back(); h.step(400); h.key(OK); wait("the pad") { h.state.google.step is Step.Pin }; assertFalse("not theirs", h.state.google.pin("2222")); assertTrue(h.state.google.step is Step.Pin); press(BACK); wait("back") { h.state.google.step == null }
    }

    /** A second TV: Sam and Riley are in the copy, this TV has a "Me" with lists. Asked, never guessed; Riley stays locked until a PIN is made here. */
    @Test fun whoIsMe() {
        open("Sam", "Riley"); val s = h.state.sync; val riley = h.state.profiles.first { it.name == "Riley" }; Profiles(s.store).setPin(riley.id, PinHash.hash("1234", riley.id)); h.state.refreshProfiles()
        h.state.google.setUp(); h.step(300); assertTrue(h.state.google.pin("1234")); h.state.google.newCode(); wait("saved", 60_000) { h.state.google.step is Step.Connected }; h.state.google.done(); val files = g.files.toMap(); h.close()
        // Another TV: nothing of the first one but Google.
        fresh(); h.activity.getSharedPreferences("sync", 0).edit().clear().commit(); h.activity.getSharedPreferences("vault", 0).edit().clear().commit(); listOf("sync", "cloud").forEach { File(h.activity.filesDir, it).deleteRecursively() }
        open("Me"); assertEquals(files.keys, g.files.keys); h.state.sync.store.put("p/${h.state.profiles.single().id}/fav/n:x", "{\"name\":\"X\"}"); section(); reach(CloudAct.SET_UP); h.key(OK); wait("intro") { on("google:side0") }; press(OK)
        wait("found", 60_000) { h.state.google.step is Step.Found }; assertTrue(on("google:btn0")); shot("who_1_found"); val w = g.files.mapValues { it.value.body.size }
        press(OK); wait("who is Me") { h.state.google.step is Step.Who }; shot("who_2_me"); assertEquals(listOf("Sam", "Riley"), (h.state.google.step as Step.Who).options.map { it.name }); press(BACK); wait("one step back") { h.state.google.step is Step.Found }; assertEquals("nothing sent before it's answered", w, g.files.mapValues { it.value.body.size }); assertNull(h.state.sync.cloud)
        press(OK); wait("who is Me") { h.state.google.step is Step.Who }; press(OK); wait("Riley's PIN", 60_000) { h.state.google.step is Step.MakePin }; wait("on a key") { on("google:key1") }; shot("who_3_pin")
        repeat(4) { press(OK) }; wait("once more") { (h.state.google.step as? Step.MakePin)?.again == true && on("google:key1") }; shot("who_4_pin_again"); press(RIGHT); repeat(4) { press(OK) }; wait("not the same") { (h.state.google.step as? Step.MakePin)?.wrong == true }; shot("who_5_pin_different")
        press(BACK); wait("later") { h.state.google.step is Step.Connected }; shot("who_6_connected"); press(OK); h.step(600)
        val all = Profiles(h.state.sync.store).list(); assertEquals(setOf("Sam", "Riley"), all.map { it.name }.toSet()); assertEquals(CloudFiles.PIN_SET, all.first { it.name == "Riley" }.pin); assertNotNull(h.state.sync.store.live("p/").firstOrNull { "/fav/n:x" in it.key })
        assertTrue("Riley's PIN is offered", UiProbe.boxes.containsKey("google:pin:0")); shot("who_7_settings_locked")
        // On "Who's watching?" too, and the same account opens it.
        h.state.openProfiles(); h.step(800); h.state.google.locked(all.first { it.name == "Riley" }); wait("why") { on("google:btn0") }; shot("who_8_locked"); press(OK); wait("a new PIN", 40_000) { h.state.google.step is Step.MakePin }; h.state.google.newPin("4321"); h.step(300); h.state.google.newPin("4321"); wait("made") { h.state.google.step == null }
        val r = Profiles(h.state.sync.store).list().first { it.name == "Riley" }; assertEquals(PinHash.hash("4321", r.id), r.pin)
    }

    /** A new TV in the set-up guide, before there's a Home at all: the people come over, the empty "Me" goes, and the guide goes on after a pick. */
    @Test fun aNewTvGetsItsPeopleInTheGuide() {
        open("Sam"); h.state.google.newCode(); wait("saved", 60_000) { h.state.google.step is Step.Connected }; val had = g.files.toMap(); assertTrue(had.isNotEmpty()); h.close()
        fresh(); listOf("sync", "vault").forEach { h.activity.getSharedPreferences(it, 0).edit().clear().commit() }; listOf("sync", "cloud").forEach { File(h.activity.filesDir, it).deleteRecursively() }
        CloudBuild.pretend = CloudBuild.Pretend(FakeGoogle.ID, FakeGoogle.SECRET, g.url); h = ShotHarness(); val s = h.state; val only = s.profiles.single(); s.sync.store.live("p/${only.id}/").forEach { s.sync.store.forget(it.key) }
        s.guide1.path = me.proctor.shieldplayer.FirstRun.Path.ONLY_TV; s.guideGo(me.proctor.shieldplayer.FirstRun.Step.WHO); h.step(1_500); shot("guide_1_who"); assertTrue("${h.texts()}", CloudCopy.FROM_GOOGLE in h.texts() && CloudCopy.TYPE_NAME in h.texts())
        h.key(OK); wait("found", 60_000) { s.google.step is Step.Found }; assertTrue("Step" in s.google.stepLine.orEmpty()); shot("guide_2_found"); press(OK); wait("who's watching", 60_000) { s.google.step == null && s.screen == Screen.Profiles }; h.step(800); shot("guide_3_people")
        assertEquals(listOf("Sam"), s.profiles.map { it.name }); assertEquals(CloudState.ON, s.sync.cloud!!.status.value.state); h.key(OK); wait("the guide goes on", 60_000) { s.screen == Screen.FirstRun || s.screen == Screen.BringFavorites }; assertFalse("not on the same step", s.guide1.step == me.proctor.shieldplayer.FirstRun.Step.WHO)
    }

    /** Joining another home's hub with Drive on, with the remote: asked before anything is merged; Back leaves it open; the answer finishes the join. */
    @Test fun joiningAnotherHome() {
        for (same in listOf(false, true)) {
            fresh(); open("Sam"); h.state.google.newCode(); wait("saved", 60_000) { h.state.google.step is Step.Connected }; h.state.google.done(); val s = h.state; val house = TestHouse("Sam", "Riley"); house.attach(s.sync)
            val t = Thread { s.sync.pair(house.url, house.hub.currentCode()!!) }.apply { start() }; wait("asked") { s.sync.homeAsk.value != null && on("google:btn0") }; t.join(5_000); assertEquals(1, s.sync.store.live("profile/").size); if (!same) shot("home_asked")
            press(BACK); wait("later") { s.sync.homeAsk.value == null }; assertTrue(s.sync.joinPending); assertTrue(s.joinWaiting); s.reopenJoin(); wait("asked again") { s.sync.homeAsk.value != null && on("google:btn0") }
            if (same) press(DOWN); press(OK); wait("joined", 60_000) { !s.sync.joinPending }; assertEquals("same $same", same, s.sync.cloud != null); assertEquals(setOf("Sam", "Riley"), Profiles(s.sync.store).list().map { it.name }.toSet())
            if (same) { val c = s.sync.cloud!!; h.step(1_000); assertFalse(c.status.value.state == CloudState.OTHER_HOME); val u = Thread { s.sync.cloudOff(send = false) }.apply { start() }; h.step(2_000); u.join(5_000) }
            if (!same) { h.close(); listOf("sync", "vault").forEach { h.activity.getSharedPreferences(it, 0).edit().clear().commit() }; listOf("sync", "cloud").forEach { File(h.activity.filesDir, it).deleteRecursively() }; g.files.clear(); g.folders.clear() }
        }
    }

    private fun connected(vararg people: String) { open(*people); h.state.google.newCode(); wait("saved", 60_000) { h.state.google.step is Step.Connected } }

    /** Off, then onto a hub, then on again: "different home" first, and saying No leaves everything as it was. */
    @Test fun onAgainAfterAnotherHub() {
        connected("Sam"); val s = h.state; s.google.done(); val off = Thread { s.sync.cloudOff() }.apply { start() }; wait("off") { s.sync.cloud == null }; off.join(5_000); val house = TestHouse("Sam", "Riley"); house.attach(s.sync)
        val t = Thread { s.sync.pair(house.url, house.hub.currentCode()!!) }.apply { start() }; wait("joined") { !s.sync.joinPending && s.sync.mode == SyncManager.Mode.CLIENT }; t.join(5_000); assertNull("not asked by the join: it's off", s.sync.homeAsk.value); val was = g.files.mapValues { it.value.body.toList() }
        s.google.newCode(); wait("different home", 40_000) { s.google.step is Step.OtherHome }; assertTrue(on("google:btn0")); press(OK); wait("left off") { s.google.step == null }; assertNull(s.sync.cloud); assertNull(s.sync.cloudVault.get(GoogleSignIn.REFRESH)); assertEquals("nothing sent", was, g.files.mapValues { it.value.body.toList() })
        s.google.newCode(); wait("different home", 40_000) { s.google.step is Step.OtherHome }; press(DOWN); press(OK); wait("whose names", 40_000) { s.google.step is Step.Found }; press(OK); wait("on, and Sam is Sam without a question", 60_000) { s.google.step is Step.Connected }; assertEquals(setOf("Sam", "Riley"), Profiles(s.sync.store).list().map { it.name }.toSet())
    }

    /** "Sign in again", cancelled while it saves; and with somebody else's account: the sign-in from before is still the one. */
    @Test fun signInAgainCanBeStopped() {
        connected("Sam"); val s = h.state; s.google.done(); val token = s.sync.cloudVault.get(GoogleSignIn.REFRESH); val mail = s.sync.cloudEmail; assertNotNull(token); say(CloudState.SIGN_IN); g.refresh = "refresh-PLANTED-2"; g.access = "access-2"
        val hold = java.util.concurrent.CountDownLatch(1); val real = s.sync.cloudStoreFor; s.google.signInAgain(); wait("the code") { s.google.step is Step.Code }; g.slow = { if (it == "about" && g.asked.count { a -> a.path.endsWith("/about") } >= 3) hold.await(15, java.util.concurrent.TimeUnit.SECONDS) }
        wait("saving", 40_000) { (s.google.step as? Step.Busy)?.text?.startsWith("Saving") == true }; press(OK); wait("closed") { s.google.step == null }; hold.countDown(); g.slow = {}; h.step(3_000); assertEquals("as it was", token, s.sync.cloudVault.get(GoogleSignIn.REFRESH)); assertEquals(mail, s.sync.cloudEmail); assertEquals(CloudState.SIGN_IN, s.sync.cloud!!.status.value.state); assertNotNull(real)
        s.google.signInAgain(); wait("signed in", 60_000) { s.google.step is Step.Connected }; assertEquals("refresh-PLANTED-2", s.sync.cloudVault.get(GoogleSignIn.REFRESH)); assertEquals(CloudState.ON, s.sync.cloud!!.status.value.state)
    }

    /** "Not my account", then the right one, which is empty: straight on, not "Whose lists go to this account?". */
    @Test fun afterNotMyAccountTheRightOneIsNoStranger() {
        connected("Sam", "Riley"); shot("not_mine_1"); g.allowed = false; press(DOWN); press(OK); wait("a new code", 40_000) { h.state.google.step is Step.Code }; assertTrue("nothing left there", g.files.isEmpty()); assertNull(h.state.sync.cloud); g.permission = "999"; g.allowed = true
        wait("connected", 60_000) { h.state.google.step is Step.Connected || h.state.google.step is Step.Whose }; assertTrue("${h.state.google.step}", h.state.google.step is Step.Connected); assertTrue(g.files.isNotEmpty())
    }

    /** Installed over the 1.50 test build: its sign-in is forgotten, its made-up file is nothing to this one, and the public update isn't offered. */
    @Test fun overTheOldTestBuild() {
        open("Sam"); val s = h.state; s.sync.cloudVault.put(GoogleSignIn.REFRESH, "refresh-of-the-test"); h.activity.getSharedPreferences("cloud_proof", 0).edit().putString("file", "x").commit(); g.files["x"] = FakeGoogle.Kept("x", "catseye-proof.json.gz", byteArrayOf(1), FakeGoogle.NOW, FakeGoogle.NOW, null); val n = g.asked.size
        fresh(); val again = SyncManager.get(h.activity); again.start(); assertNull(again.cloudVault.get(GoogleSignIn.REFRESH)); assertNull(again.cloud); assertTrue(h.activity.getSharedPreferences("cloud_proof", 0).all.isEmpty()); assertEquals("Google isn't asked anything", n, g.asked.size)
        SyncManager.Companion::class.java.enclosingClass.getDeclaredField("instance").apply { isAccessible = true }.set(null, s.sync); s.google.newCode(); wait("on, as if it weren't there", 60_000) { s.google.step is Step.Connected }; assertTrue((s.google.step as Step.Connected).made); assertTrue("left alone", "x" in g.files)
        val u = me.proctor.shieldplayer.Updater(h.activity); assertEquals(me.proctor.shieldplayer.Updater.Answer.OwnBuild, u.check()); assertFalse(u.dueForCheck())
    }

    /** The code can take minutes to type: no screen saver over it (office TV, 12/29). Only while it shows; and a TV that slept, or an app that was left, still finishes. */
    @Test fun theCodeStaysUpAndOutlivesTheScreen() {
        fun awake() = h.activity.window.attributes.flags and android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON != 0
        g.allowed = false; open("Sam"); h.state.google.setUp(); h.step(800); assertFalse("not for the explanation", awake()); h.state.google.newCode(); wait("the code") { h.state.google.step is Step.Code }; assertTrue(awake())
        h.state.google.back(); h.step(600); assertFalse("cancelled", awake()); h.state.google.newCode(); wait("the code") { h.state.google.step is Step.Code }; assertTrue(awake())
        // Home, or the TV asleep, while the phone says yes.
        h.controller.pause().stop(); h.settle(600); assertFalse("never while the app is away", awake()); g.allowed = true; h.settle(8_000); h.controller.start().resume(); wait("connected all the same", 60_000) { h.state.google.step is Step.Connected }; assertFalse("done with it", awake()); assertTrue(g.files.isNotEmpty())
        // The Wi-Fi asleep with it: the code is still good when it's back.
        h.state.google.done(); g.allowed = false; h.state.google.newCode(); wait("the code") { h.state.google.step is Step.Code }; h.controller.pause().stop(); g.say("token", FakeGoogle.HOTEL, FakeGoogle.Say(503, "", "text/plain")); h.settle(12_000); g.allowed = true; h.controller.start().resume(); assertTrue(h.state.google.step.let { it is Step.Code || it is Step.Connected || it is Step.Busy }); wait("connected", 90_000) { h.state.google.step is Step.Connected }
        // It ran out meanwhile: said, with a new one a press away.
        h.state.google.done(); g.allowed = false; h.state.google.newCode(); wait("the code") { h.state.google.step is Step.Code }; org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMinutes(31)); wait("ran out") { (h.state.google.step as? Step.Trouble)?.title == CloudCopy.RAN_OUT }; assertFalse(awake())
    }

    /** A button goes away under the remote as the state changes: focus stays in Google Drive's part, and Settings stays on Hub and sync. */
    @Test fun focusOutlivesTheButtons() {
        open("Sam"); val folder = FakeFolder({ System.currentTimeMillis() }); h.state.sync.cloudStoreFor = { f -> FakeDrive(folder).also { d -> d.onTime = { t -> f(t, 0) } } }; val t = Thread { h.state.sync.cloudOn() }.apply { start() }; h.step(3_000); t.join(5_000); h.state.sync.cloudPace.now()
        section(); reach(CloudAct.SYNC_NOW); h.key(DOWN); if (!on("google:DELETE")) { h.key(RIGHT); h.key(RIGHT) }; assertTrue(on("google:DELETE")); say(CloudState.SIGN_IN); h.step(1_200); assertTrue("${UiProbe.focused.filterValues { it }.keys}", on("google:SIGN_IN"))
        h.key(RIGHT); assertTrue(on("google:TURN_OFF")); say(CloudState.ON); h.step(1_200); assertTrue(CloudAct.entries.any { on("google:${it.name}") }); assertTrue(UiProbe.boxes.containsKey("google"))
    }
    private fun say(s: CloudState) { @Suppress("UNCHECKED_CAST") (CloudSync::class.java.getDeclaredField("said").apply { isAccessible = true }.get(h.state.sync.cloud) as MutableStateFlow<CloudSync.Status>).value = CloudSync.Status(s, System.currentTimeMillis() - 125_000) }
}

/** Every screen and every line, with short names and with the longest there can be. */
abstract class GoogleEveryScreen(private val scale: Float) : GoogleShots() {
    private val tag = if (scale > 1f) "big_" else ""
    private val LONG = "Maximiliana-Alexandrinas"; private val LONG2 = "Bartholomew-Christophers"
    private fun p(n: String, i: Int) = Profile("id$i", n, "HASH", i.toLong())
    private fun code(c: String) = GoogleSignIn.Code::class.java.declaredConstructors.maxBy { it.parameterCount }.let { k -> k.isAccessible = true; k.newInstance(*(listOf<Any?>(c, "https://www.google.com/device", "device-PLANTED", 1_800_000L, 5_000L) + if (k.parameterCount > 5) listOf(null) else emptyList()).toTypedArray<Any?>()) as GoogleSignIn.Code }

    @Test fun everyScreen() {
        open("Sam", "Riley"); assertEquals(scale, h.activity.resources.configuration.fontScale, 0.001f); val none: () -> Unit = {}; val mail = "samandriley@example.com"; val longMail = "a.very.long.address.of.somebody.at.home@example-mail-provider.com"
        fun trouble(o: GoogleSignIn.Outcome) = CloudCopy.ended(o).let { (t, b) -> Step.Trouble(t, b, CloudCopy.NEW_CODE, none) }
        val many = (1..8).map { p("Bartholomew-Christoph $it", it) }
        val all = listOf<Triple<String, String?, Step>>(
            Triple("intro", null, Step.Intro(listOf("Sam", "Riley"))), Triple("intro_long", null, Step.Intro(listOf(LONG, LONG2, "Kim", "Al"))), Triple("asking", null, Step.Busy(CloudCopy.ASKING, null, CloudCopy.CANCEL)),
            Triple("code", null, Step.Code(code("HXKB-TRNW"))), Triple("code_15_wide", null, Step.Code(code("WWWWWWW-WWWWWWW"))), Triple("ran_out", null, trouble(GoogleSignIn.Outcome.RAN_OUT)), Triple("pressed_no", null, trouble(GoogleSignIn.Outcome.PRESSED_NO)),
            Triple("no_folder", null, trouble(GoogleSignIn.Outcome.NO_FOLDER)), Triple("work_account", null, trouble(GoogleSignIn.Outcome.WORK_ACCOUNT)), Triple("offline", null, Step.Trouble("Can't reach Google right now.", CloudCopy.NOTHING_CONNECTED, CloudCopy.TRY_AGAIN, none)),
            Triple("looking", null, Step.Busy(CloudCopy.LOOKING, null, CloudCopy.CANCEL)), Triple("found", null, Step.Found(mail, listOf("Sam", "Riley"))), Triple("found_long_guide", "Step 3 of 5", Step.Found(longMail, listOf(LONG, LONG2, "Kim", "Al"))),
            Triple("nothing_guide", "Step 3 of 5", Step.Nothing(mail)), Triple("who", null, Step.Who("Me", 12, listOf("Sam", "Riley"), listOf(CopyPerson("1", "Sam", false), CopyPerson("2", "Riley", true)))),
            Triple("who_long", null, Step.Who(LONG, 0, listOf(LONG2, "Riley", "Kim"), listOf(CopyPerson("1", LONG2, false), CopyPerson("2", "Riley", true), CopyPerson("3", "Kim", true)))),
            Triple("who_many", null, Step.Who("Me", 1, listOf("Sam", "Riley", "Kim", "Al", "Bo", "Jo"), listOf("Sam", "Riley", "Kim", "Al", "Bo", "Jo").mapIndexed { i, n -> CopyPerson("$i", n, false) })),
            Triple("whose", null, Step.Whose(mail, listOf(p("Sam", 1), p("Riley", 2)))), Triple("whose_picked", null, Step.Whose(mail, listOf(p("Sam", 1), p("Riley", 2)), setOf("id1"))), Triple("whose_none", null, Step.Whose(mail, listOf(p("Sam", 1), p("Riley", 2)), told = true)), Triple("whose_eight", null, Step.Whose(longMail, many, setOf("id2"))),
            Triple("other_home", null, Step.OtherHome(listOf("Sam", "Riley"))), Triple("other_home_long", null, Step.OtherHome(listOf(LONG, LONG2, "Kim"))), Triple("was_deleted", null, Step.WasDeleted), Triple("newer", null, Step.Newer), Triple("saving", null, Step.Busy(CloudCopy.saving(listOf("Sam", "Riley")), CloudCopy.SAVING_NOTE, CloudCopy.CLOSE)),
            Triple("make_pin_guide", "Step 3 of 5", Step.MakePin(p("Riley", 1))), Triple("make_pin_long", null, Step.MakePin(p(LONG, 1), wrong = true, n = 2)), Triple("locked", null, Step.Locked(p("Riley", 1))), Triple("locked_long", null, Step.Locked(p(LONG, 1))),
            Triple("connected", null, Step.Connected(mail, listOf("Sam", "Riley"), true)), Triple("connected_long", null, Step.Connected(longMail, listOf(LONG, LONG2, "Kim"), true)),
            Triple("ask_off", null, Step.AskOff), Triple("turning_off", null, Step.Busy(CloudCopy.TURNING_OFF, CloudCopy.TURNING_OFF_BODY, CloudCopy.DONT_WAIT)), Triple("ask_delete", null, Step.AskDelete), Triple("deleting", null, Step.Busy(CloudCopy.DELETING_NOW, null, CloudCopy.STOP)),
            Triple("not_deleted", null, Step.Trouble(CloudCopy.NOT_DELETED, "Can't reach Google right now.", CloudCopy.TRY_AGAIN, none)), Triple("deleted", null, Step.Deleted), Triple("pin_first", null, Step.Pin(listOf(p("Riley", 1)))), Triple("pin_first_long", null, Step.Pin(listOf(p(LONG, 1)))))
        val wrong = ArrayList<String>()
        for ((name, line, s) in all) { up(null); h.step(200); UiProbe.boxes.keys.filter { it.startsWith("google:") }.forEach { UiProbe.boxes.remove(it) }; UiProbe.values.keys.filter { it.startsWith("pill:") || it == "google:fit" }.forEach { UiProbe.values.remove(it) }; UiProbe.focused.clear(); line(line); up(s); h.step(1_300); shot("$tag$name"); check(name, wrong) }
        up(null); line(null); h.state.sync.homeAsk.value = SyncManager.PairResult.OtherHome(listOf("Sam", "Riley")); h.step(1_200); shot("${tag}home"); check("home", wrong); h.state.sync.homeAsk.value = SyncManager.PairResult.OtherHome(listOf(LONG, LONG2, "Kim")); h.step(1_200); shot("${tag}home_long"); check("home_long", wrong)
        assertTrue(wrong.joinToString("\n"), wrong.isEmpty())
    }

    /** All of it on the screen, inside the safe area, every label whole, and something has focus. */
    private fun check(name: String, wrong: MutableList<String>) {
        if (!name.startsWith("pin_first")) {
            val fit = UiProbe.values["google:fit"].orEmpty(); Regex("(\\d+) of (\\d+)").find(fit)?.let { m -> if (m.groupValues[1].toInt() > m.groupValues[2].toInt()) wrong += "$name runs off: $fit" } ?: run { wrong += "$name never drew ($fit)" }
            println("google $scale $name: $fit")
        }
        UiProbe.values.filter { (k, v) -> k.startsWith("pill:") && v != "ok" }.forEach { (k, v) -> wrong += "$name: $k $v" }
        if (UiProbe.focused.none { it.value }) wrong += "$name: nothing has focus"
        UiProbe.boxes["google:thecode"]?.let { if (it.width > 1_200f || it.height < 90f) wrong += "$name: the code is $it" }
    }

    @Test fun everyLineInSettings() {
        open("Sam", "Riley"); val folder = FakeFolder({ System.currentTimeMillis() }); h.state.sync.cloudStoreFor = { f -> FakeDrive(folder).also { d -> d.onTime = { t -> f(t, 0) } } }; h.state.sync.cloudEmail = "samandriley@example.com"
        section(); reach(CloudAct.SET_UP); val t0 = System.currentTimeMillis(); h.step(5_000) { UiProbe.boxes["google"]!!.bottom <= 1_080f && UiProbe.boxes["google:SET_UP"]!!.height >= 80f }; println("google $scale settled in ${System.currentTimeMillis() - t0} ms: ${UiProbe.boxes["google"]}"); shot("${tag}set_off"); UiProbe.boxes.getValue("google").let { assertTrue("all of it is on screen: $it", it.bottom <= 1_080f && it.height > 300f) }; UiProbe.boxes.getValue("google:SET_UP").let { assertTrue("$it", it.height >= 80f) }; h.state.sync.cloudDeleted.value = true; shot("${tag}set_off_deleted_there"); h.state.sync.cloudDeleted.value = false
        val t = Thread { h.state.sync.cloudOn() }.apply { start() }; h.step(3_000); t.join(5_000); h.step(500); val wrong = ArrayList<String>()
        @Suppress("UNCHECKED_CAST") val said = CloudSync::class.java.getDeclaredField("said").apply { isAccessible = true }.get(h.state.sync.cloud) as MutableStateFlow<CloudSync.Status>
        for (s in CloudState.entries - setOf(CloudState.OFF, CloudState.CODE, CloudState.CHOOSING)) {
            UiProbe.values.keys.filter { it.startsWith("pill:") }.forEach { UiProbe.values.remove(it) }; said.value = CloudSync.Status(s, System.currentTimeMillis() - 125_000); h.step(900); shot("${tag}set_${s.name.lowercase()}")
            if (CloudAct.entries.none { on("google:${it.name}") }) wrong += "$s lost the focus: ${UiProbe.focused.filterValues { it }.keys}"
            UiProbe.boxes.getValue("google:line").let { if (it.height < 40f || it.top < 0f) wrong += "$s: the line is out of sight ($it)" }
            CloudAct.entries.forEach { a -> UiProbe.values["pill:${a.label}"]?.let { if (it != "ok") wrong += "$s: ${a.label} $it" } }
        }
        assertTrue(wrong.joinToString("\n"), wrong.isEmpty())
    }
}
@RunWith(RobolectricTestRunner::class) @GraphicsMode(GraphicsMode.Mode.NATIVE) @Config(sdk = [36], qualifiers = "w960dp-h540dp-land-xhdpi", fontScale = 1.0f)
class GoogleEveryScreenTest : GoogleEveryScreen(1f)
@RunWith(RobolectricTestRunner::class) @GraphicsMode(GraphicsMode.Mode.NATIVE) @Config(sdk = [36], qualifiers = "w960dp-h540dp-land-xhdpi", fontScale = 2.0f)
class GoogleEveryScreenBigTest : GoogleEveryScreen(2f)
