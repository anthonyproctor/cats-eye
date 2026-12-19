package me.proctor.shieldplayer.preview

import android.app.AlarmManager
import android.app.NotificationManager
import android.app.Service
import me.proctor.shieldplayer.ReminderAlarm
import me.proctor.shieldplayer.Screen
import me.proctor.shieldplayer.SettingsMenu
import me.proctor.shieldplayer.sync.HubService
import me.proctor.shieldplayer.sync.LocalVault
import me.proctor.shieldplayer.sync.SyncManager
import me.proctor.shieldplayer.ui.ReminderUi
import me.proctor.shieldplayer.ui.UiProbe
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowPowerManager
import java.io.File

/**
 * 1.37 second opinion (docs/reviews/antigravity-second-opinion-1.37.md) #1, #2, #4 to #6: nothing preview does reaches
 * system state that outlives it. No hub (no foreground service, notification, wake or Wi-Fi lock, Keystore key), no
 * notification permission prompt or alarm from a reminder, no UDP, no trailer page, a left-over ".xml.bak" wiped, and
 * no restart when the marker can't be written.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w960dp-h540dp-land-xhdpi")
class PreviewSystemStateTest {
    private val app get() = RuntimeEnvironment.getApplication()

    @Before fun previewOff() = Preview.resetForTest()
    @After fun previewOffAfter() = Preview.resetForTest()

    @Test fun becomingTheHubIsRefusedInPreview() {
        Preview.enterForTest()
        val sync = SyncManager.get(PreviewContext(app))
        assertFalse(sync.becomeHub())
        assertEquals(SyncManager.Mode.NONE, sync.mode)
        assertNull("no pairing code", sync.pairingCode())
        assertNull("no hub service started", shadowOf(app).nextStartedService)
        assertTrue(sync.moveHubHere("http://192.168.1.20:8765", "123456").contains("off in preview"))
        assertNull("still no hub service", shadowOf(app).nextStartedService)
        sync.leaveHub() // refused quietly: a real hub's service (if one runs) is not this process's to stop
        assertNull("no stopService either", shadowOf(app).nextStoppedService)
        assertTrue((NetGate.refusals["become-hub"] ?: 0) > 0)
    }

    @Test fun aStickyHubRestartInAPreviewProcessStopsBeforeAnything() {
        Preview.enterForTest()
        val ctl = Robolectric.buildService(HubService::class.java).create()
        val svc = ctl.get()
        val r = svc.onStartCommand(null, 0, 1)
        assertEquals("not restarted again", Service.START_NOT_STICKY, r)
        assertTrue("stopped itself", shadowOf(svc).isStoppedBySelf)
        val nm = app.getSystemService(NotificationManager::class.java)
        assertTrue("no notification", shadowOf(nm).allNotifications.isEmpty())
        assertTrue("no notification channel", shadowOf(nm).notificationChannels.isEmpty())
        assertNull("not in the foreground", shadowOf(svc).lastForegroundNotification)
        assertNull("no wake lock", ShadowPowerManager.getLatestWakeLock())
    }

    @Test fun theHubServiceStillRunsOutsidePreview() { // the control for the test above
        val svc = Robolectric.buildService(HubService::class.java).create().get()
        assertEquals(Service.START_STICKY, svc.onStartCommand(null, 0, 1))
        assertNotNull(shadowOf(svc).lastForegroundNotification)
        assertNotNull(ShadowPowerManager.getLatestWakeLock())
        svc.onDestroy()
    }

    @Test fun theVaultKeepsItsKeyInMemoryInPreview() {
        Preview.enterForTest()
        val v = LocalVault(PreviewContext(app))
        v.put("x", "made-up")
        assertEquals("made-up", v.get("x"))
        assertFalse("no key file", File(app.noBackupFilesDir, "vault.key").exists())
        assertFalse("no key file in the preview folder either", File(File(app.noBackupFilesDir, Preview.DIR), "vault.key").exists())
    }

    @Test fun aReminderInPreviewAsksNoPermissionAndSetsNoAlarm() {
        Preview.enterForTest()
        val act = Robolectric.buildActivity(PreviewTestActivity::class.java).setup().get()
        val start = System.currentTimeMillis() / 1000 + 3600
        val msg = ReminderUi.toggleGame(act, "g1", "nfl:den", "Made-up game", start, null, "Made-up network")
        assertTrue(msg, msg.startsWith("Reminder set"))
        ReminderAlarm.askPermission(act)
        assertNull("no permission prompt", shadowOf(act).lastRequestedPermission)
        assertTrue("no alarm", shadowOf(app.getSystemService(AlarmManager::class.java)).scheduledAlarms.isEmpty())
    }

    @Test fun outsidePreviewTheReminderStillAsks() { // the control for the test above
        val act = Robolectric.buildActivity(PreviewTestActivity::class.java).setup().get()
        ReminderAlarm.askPermission(act)
        assertNotNull(shadowOf(act).lastRequestedPermission)
    }

    @Test fun udpIsLockedToo() {
        Preview.enterForTest()
        val before = NetGate.socketRefusals
        try { java.net.DatagramSocket(0); fail("UDP socket bound") } catch (e: java.io.IOException) { }
        try { java.net.MulticastSocket(null).bind(java.net.InetSocketAddress(5353)); fail("multicast socket bound") } catch (e: java.io.IOException) { }
        assertTrue(NetGate.socketRefusals >= before + 2)
    }

    @Test fun aTrailerIsRefusedBeforeTheWebViewLoadsAnything() {
        Preview.enterForTest()
        var failed = 0
        me.proctor.shieldplayer.ui.TrailerHost.play(app, "dQw4w9WgXcQ", { fail("started") }, { failed++ })
        me.proctor.shieldplayer.ui.TrailerHost.playFull(app, "dQw4w9WgXcQ", { fail("started") }, { failed++ })
        assertEquals(2, failed)
        assertEquals(2, NetGate.refusals["trailer"])
    }

    @Test fun aLeftOverSettingsBackupIsWiped() {
        val dir = File(app.applicationInfo.dataDir, "shared_prefs").apply { mkdirs() }
        val bak = File(dir, Preview.PREFS_PREFIX + "reminders.xml.bak").apply { writeText("<map/>") }
        assertTrue(Preview.leftovers(app).isNotEmpty())
        Preview.wipe(app)
        assertFalse(bak.exists())
        assertEquals(emptyList<String>(), Preview.leftovers(app))
    }

    @Test fun theAppKeepsTheSystemsBaseContextInPreview() { // review M1
        val base = app.baseContext
        File(base.filesDir, "preview.next").createNewFile() // what the button leaves
        val a = CatsEyeApp()
        val attach = CatsEyeApp::class.java.getDeclaredMethod("attachBaseContext", android.content.Context::class.java)
        attach.isAccessible = true
        attach.invoke(a, base) // what the system does first in a new process
        assertTrue("the marker started a preview", Preview.active && a.previewing)
        // ActivityThread.handleReceiver does `(ContextImpl) app.getBaseContext()` before any manifest receiver runs
        // (android-37 ActivityThread.java:5345). With a PreviewContext there, a reminder alarm crashed the preview.
        assertTrue("base is ${a.baseContext.javaClass.name}", Class.forName("android.app.ContextImpl").isInstance(a.baseContext))
        // And the app's own files and settings still go to the preview folders.
        assertEquals(File(base.filesDir, Preview.DIR).path, a.filesDir.path)
        assertEquals(File(base.noBackupFilesDir, Preview.DIR).path, a.noBackupFilesDir.path)
        a.getSharedPreferences("probe", 0).edit().putString("k", "v").commit()
        assertTrue(Preview.prefsNames(base).contains(Preview.PREFS_PREFIX + "probe"))
        assertFalse("nothing in the real settings", File(base.applicationInfo.dataDir, "shared_prefs/probe.xml").exists())
        Preview.wipe(base)
    }

    @Test fun everyContextStorageMethodIsRedirectedOnBothClasses() { // re-check R4
        // Context's storage methods, read off the class. android-all also has @hide ones an app can't override; [hidden] names
        // them (checked against the compile SDK's android.jar: none of them is public API).
        val storage = Regex("""Dir|Dirs|Database|SharedPreferences|File|fileList|^create\w*Context$|^databaseList$""")
        val hidden = setOf("getSharedPreferencesPath", "getPreloadsFileCache", "getCrateDir", "createCredentialProtectedStorageContext",
            "createApplicationContext", "createPackageContextAsUser", "createContextAsUser", "createTokenContext", "createWindowContextAsUser",
            "createSystemUiContext", "createDisplayContextWithWindowTypes", "isCredentialProtectedStorage", "isDeviceProtectedStorage",
            "createContextForSdkInSandbox", "getSharedPrefsFile", "reloadSharedPreferences", "createFeatureContext", "getDatabasesDir", "getAutofillClient", "getSharedPreferences(File,int)")
        val pub = android.content.Context::class.java.methods.filter { java.lang.reflect.Modifier.isPublic(it.modifiers) && storage.containsMatchIn(it.name) }
            .filter { it.name !in hidden && "${it.name}(${it.parameterTypes.joinToString(",") { p -> p.simpleName }})" !in hidden }
        assertTrue("found them (${pub.size})", pub.size >= 30)
        for (cls in listOf(PreviewContext::class.java, CatsEyeApp::class.java)) {
            val missing = pub.filter { m -> runCatching { cls.getDeclaredMethod(m.name, *m.parameterTypes) }.isFailure }
                .map { "${it.name}(${it.parameterTypes.joinToString { p -> p.simpleName }})" }
            assertEquals("${cls.simpleName} doesn't redirect", emptyList<String>(), missing)
        }
    }

    @Test fun databasesAndDerivedContextsStayInPreview() { // re-check R4
        val base = app.baseContext
        val p = PreviewContext(base)
        p.openOrCreateDatabase("probe.db", 0, null).close()
        assertTrue(File(File(base.filesDir, Preview.DIR), "databases/probe.db").isFile)
        assertFalse(File(base.applicationInfo.dataDir, "databases/probe.db").exists())
        assertTrue(p.databaseList().contains("probe.db"))
        assertTrue(p.deleteDatabase("probe.db"))
        val cfg = p.createConfigurationContext(android.content.res.Configuration(app.resources.configuration))
        assertEquals(p.filesDir.path, cfg.filesDir.path)
        assertTrue(p.createDeviceProtectedStorageContext() === p)
        assertTrue(p.obbDir.path.startsWith(p.filesDir.path))
        Preview.wipe(base)
    }

    @Test fun anOldRealNotificationTappedInPreviewTunesNothing() { // review L1
        val now = System.currentTimeMillis() / 1000
        val r = me.proctor.shieldplayer.Reminder("s1", "Made-up channel", "Made-up show", now + 3600, now + 7200)
        me.proctor.shieldplayer.ReminderStore.save(app, me.proctor.shieldplayer.ReminderList.parse(null).add(r, now)!!)
        val tap = android.content.Intent(app, me.proctor.shieldplayer.ReminderActivity::class.java).putExtra(ReminderAlarm.EXTRA_KEY, r.key)
        Preview.enterForTest()
        Robolectric.buildActivity(me.proctor.shieldplayer.ReminderActivity::class.java, tap).create()
        assertNull("nothing handed to the preview", me.proctor.shieldplayer.PendingTune.take())
        Preview.resetForTest() // the control: outside preview the same tap tunes
        Robolectric.buildActivity(me.proctor.shieldplayer.ReminderActivity::class.java, tap).create()
        assertEquals(r.key, me.proctor.shieldplayer.PendingTune.take())
    }

    @Test fun noMarkerMeansNoRestart() {
        val act = Robolectric.buildActivity(PreviewTestActivity::class.java).setup().get()
        val saved = Preview.restarter
        var restarts = 0
        Preview.restarter = { restarts++ }
        try {
            val marker = File(app.filesDir, "preview.next")
            marker.deleteRecursively(); marker.mkdirs() // a folder where the marker goes: createNewFile can't
            assertFalse(Preview.open(act))
            assertEquals("no restart without the marker", 0, restarts)
            marker.deleteRecursively()
            assertTrue(Preview.open(act))
            assertEquals(1, restarts)
            assertTrue(marker.isFile)
        } finally { Preview.restarter = saved; File(app.filesDir, "preview.next").deleteRecursively() }
    }
}

/** The Settings page in preview: no "This TV is the hub" and no setup page, a plain line instead. A class of its own
 *  (it boots the whole app). */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w960dp-h540dp-land-xhdpi")
class PreviewHubSettingsTest {
    @After fun previewOff() = Preview.resetForTest()

    @Test fun hubAndSetupButtonsAreGoneInPreview() {
        val h = PreviewHarness()
        UiProbe.boxes.clear()
        h.state.screen = Screen.Settings; h.settle(2_000)
        SettingsMenu.jumpTo = SettingsMenu.Block.HUB_AND_SYNC; h.settle(3_000) // shows and scrolls to the block
        h.shot("preview_settings_hub", 500) // drawing the frame runs the layout callbacks the probes read
        assertNotNull("the preview line shows (${UiProbe.boxes.keys})", UiProbe.boxes["sync:preview"])
        assertNull("no This TV is the hub", UiProbe.boxes["sync:becomehub"])
        assertNull("no setup page button", UiProbe.boxes["sync:setup"])
        assertNull(shadowOf(h.real as android.app.Application).nextStartedService)
    }
}
