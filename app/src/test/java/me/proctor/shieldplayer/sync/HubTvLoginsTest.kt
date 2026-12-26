package me.proctor.shieldplayer.sync

import android.content.Context
import me.proctor.shieldplayer.CustomSetup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

private fun app(): Context = org.robolectric.RuntimeEnvironment.getApplication()
private fun login(n: Int) = PoolLogin("aaaa0$n", "Demo $n", "demo-public", "demo$n", "made-up-$n")
private fun hubFile() = File(app().noBackupFilesDir, "hub/state.json")
/** The logins still in the hub's own file, read the way a restart reads it. */
private fun inHubFile(): List<String?> = HubCore("x", "x", File(app().noBackupFilesDir, "hub.key").readBytes()).apply { loadState(hubFile().readText()) }.logins().map { Json.s(it, "id") }
private fun api(s: SetupServer, path: String, vararg f: Pair<String, Any?>) = Json.parseObj(s.api("POST", path, mapOf(*f)))!!

/** 1.48: a hub TV's logins go into its backup, and stay on its list when it stops being the hub. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class HubTvLoginsTest {
    @Test fun theyAreBackedUpAndComeHome() {
        val sync = SyncManager.get(app()); Profiles(sync.store).add("Me"); val srv = SetupServer(app()) { }
        sync.addLogin(login(1)); runCatching { sync.becomeHub() }; assertEquals(SyncManager.Mode.SELF, sync.mode)
        sync.setOpenSubtitles(mapOf("key" to "abc", "username" to "u", "password" to "p"))
        assertTrue(sync.addLogin(login(2)))

        assertEquals("the passphrase is still needed", false, api(srv, "/api/backup/export", "logins" to true, "passphrase" to "")["ok"])
        val out = api(srv, "/api/backup/export", "logins" to true, "passphrase" to "horse")
        assertEquals(2, (out["logins"] as Number).toInt())
        val file = out["file"] as String
        assertFalse("never in the clear", "made-up" in file)
        assertEquals(setOf("aaaa01", "aaaa02"), PoolLogin.list(Backup.read(file, "horse").logins).map { it.id }.toSet())
        assertEquals("a backup without them has none", false, "logins" in Json.parseObj(api(srv, "/api/backup/export")["file"] as String)!!)
        assertEquals("That passphrase doesn't open", (api(srv, "/api/backup/import", "file" to file, "passphrase" to "cow")["message"] as String).take(28))
        assertTrue("logins" in (api(srv, "/api/backup/import", "file" to file)["message"] as String))

        sync.leaveHub()
        assertEquals("both logins are on this TV's list", setOf("aaaa01", "aaaa02"), sync.loginLabels().map { it.id }.toSet())
        assertEquals("with their passwords", setOf("made-up-1", "made-up-2"), sync.localPool().map { it.password }.toSet())
        assertEquals("and not in the hub's file as well", emptyList<String>(), inHubFile())
        runCatching { sync.becomeHub() }
        assertEquals("back again as the hub", setOf("aaaa01", "aaaa02"), sync.loginLabels().map { it.id }.toSet())
        assertTrue("one copy", sync.localPool().isEmpty()); assertEquals(2, inHubFile().size)
        val again = HubCore("x", "x", File(app().noBackupFilesDir, "hub.key").readBytes()).apply { loadState(hubFile().readText()) }
        assertNotNull("the household's other keys are still there", again.readSecrets()["opensubtitles"])
    }
}

/** Upgrade: a TV that stopped being the hub on 1.47 has its logins in the hub's file only. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class StoppedHubUpgradeTest {
    @Test fun itsLoginsComeBack() {
        val key = ByteArray(32) { 5 }
        File(app().noBackupFilesDir, "hub.key").writeBytes(key)
        var saved = ""
        // As 1.47 wrote them: the first moved in with the hub, the second added on the TV while it was the hub (under its device id).
        HubCore("own", "TV", key, persist = { saved = it() }).setLogins(listOf(login(1).toMap(), login(2).toMap() + ("shared_by" to "thistv0123456789")))
        hubFile().parentFile!!.mkdirs(); hubFile().writeText(saved)
        app().getSharedPreferences("sync", Context.MODE_PRIVATE).edit().putString("own_hub_id", "own").putString("mode", "NONE").putString("device_id", "thistv0123456789").commit()
        val sync = SyncManager.get(app()); sync.start()
        assertEquals(setOf("aaaa01", "aaaa02"), sync.loginLabels().map { it.id }.toSet())
        assertEquals(emptyList<String>(), inHubFile())
        assertTrue("once: one removed here stays removed", sync.removeLogin("aaaa01"))
        assertEquals(listOf("aaaa02"), sync.localPool().map { it.id })
    }
}

/** A TV that uses another hub: no logins in its backup, said plainly, and its name goes to the hub. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class JoinedTvPageTest {
    @Test fun thePageSaysWhatTheHubKeeps() {
        val sync = SyncManager.get(app()); val srv = SetupServer(app()) { }
        val house = me.proctor.shieldplayer.shots.TestHouse("Robin").apply { attach(sync) }
        sync.pair(house.url, house.hub.currentCode(), "Bedroom")
        sync.currentProfile = house.ids["Robin"]
        assertEquals(SyncManager.Mode.CLIENT, sync.mode)
        fun state() = Json.parseObj(srv.api("GET", "/api/state", emptyMap<String, Any>()))!!["state"] as Map<*, *>
        assertEquals("the box is off", false, (state()["hub"] as Map<*, *>)["holdsLogins"])
        val r = api(srv, "/api/backup/export", "logins" to true, "passphrase" to "horse")
        assertEquals(false, r["ok"]); assertNull(r["file"]); assertTrue("hub keeps the logins" in (r["message"] as String))
        assertEquals("the rest still backs up", true, api(srv, "/api/backup/export")["ok"])
        assertTrue("leaving takes nothing of the household's", sync.localPool().isEmpty())

        assertEquals(true, api(srv, "/api/device", "name" to "Kitchen")["ok"])
        assertEquals("Kitchen", sync.deviceName)
        assertTrue("the hub was told: ${house.asked}", house.asked.any { it.startsWith("/v1/device/name") })

        // A key the hub hands out: this TV can't take it off, and says so.
        val key = "0123456789abcdef0123456789abcdef"
        house.hub.writeSecrets(house.hub.mergeSecrets(house.hub.readSecrets(), mapOf("tmdb" to mapOf("key" to key))))
        sync.addLogin(login(3)) // any change here reads the hub's keys again
        assertTrue(sync.tmdbFromHub); assertEquals(true, state()["tmdbFromHub"])
        assertEquals(false, api(srv, "/api/tmdb", "key" to "")["ok"])
        assertTrue(me.proctor.shieldplayer.Tmdb.hasKey(app()))
        sync.leaveHub()
        assertTrue("not the household's logins", sync.localPool().isEmpty())
        assertEquals("the TV's own again", true, api(srv, "/api/tmdb", "key" to "")["ok"])
        assertFalse(me.proctor.shieldplayer.Tmdb.hasKey(app()))
    }
}

/** The page's PIN, custom setup and export. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SetupPageButtonsTest {
    @Test fun eachOneReachesTheTv() {
        val sync = SyncManager.get(app()); val me = Profiles(sync.store).add("Me").id; sync.currentProfile = me
        var told = 0; val srv = SetupServer(app()) { told++ }
        api(srv, "/api/profiles/pin", "id" to me, "pin" to "4815")
        val withPin = srv.api("GET", "/api/state", emptyMap<String, Any>())
        assertFalse("the page never hears the PIN", "4815" in withPin || Profiles(sync.store).list().single().pin in withPin)
        assertEquals("PIN removed.", api(srv, "/api/profiles/pin", "id" to me, "pin" to "")["message"])
        assertEquals("", Profiles(sync.store).list().single().pin)
        val html = app().assets.open("setup.html").use { it.readBytes().toString(Charsets.UTF_8) }
        // The Remove PIN button itself is pressed in tools/test_setup_page.mjs, which runs the page's script.
        assertFalse("the sample uses a layout that exists", "\"cinema\"" in html)

        // Export current, with nothing loaded: what Home uses, and it can be applied again.
        fun custom() = CustomSetup.parse(((Json.parseObj(srv.api("GET", "/api/state", emptyMap<String, Any>()))!!["state"] as Map<*, *>)["custom"]) as String)
        assertEquals(emptyList<String>(), custom().errors)
        assertEquals(listOf("featured", "continue", "teams", "my_shows", "my_movies", "recent_shows", "recent_movies"), custom().config!!.rows.map { it.id })
        assertEquals(true, api(srv, "/api/custom", "text" to """{"version":1,"home":["my_movies"]}""")["ok"])
        assertEquals(listOf("my_movies"), custom().config!!.rows.map { it.id })
        val before = told
        api(srv, "/api/custom", "text" to "")
        assertEquals("the TV hears about Remove", before + 1, told)
        assertTrue(sync.store.live("p/$me/home/config").isEmpty())
    }
}

/** The hub twice: the second time it has another id there, and a login added then carries that one. It still comes home. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class HubTwiceTest {
    @Test fun loginsFromTheSecondTimeComeHomeToo() {
        val sync = SyncManager.get(app()); Profiles(sync.store).add("Me")
        runCatching { sync.becomeHub() }; val first = sync.pairingForTest()!!.deviceId; sync.addLogin(login(1)); sync.leaveHub()
        runCatching { sync.becomeHub() }; val second = sync.pairingForTest()!!.deviceId; sync.addLogin(login(2))
        assertTrue("another id: $first, $second", first != second)
        assertEquals(2, sync.loginsToBackUp())
        sync.leaveHub()
        assertEquals(setOf("aaaa01", "aaaa02"), sync.localPool().map { it.id }.toSet()); assertEquals(emptyList<String>(), inHubFile())
        // Both ids are written down, so a login left in the file under either is known as this TV's at a later start.
        val ids = app().getSharedPreferences("sync", Context.MODE_PRIVATE).getStringSet("self_hub_ids", null).orEmpty()
        assertTrue("$ids", first in ids && second in ids)
    }
}

/** A login another TV shared, not approved yet, is that TV's: stopping the hub neither takes it nor loses it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SharedLoginStaysTest {
    @Test fun itWaitsWithTheHub() {
        File(app().noBackupFilesDir, "hub.key").writeBytes(ByteArray(32) { 5 })
        var saved = ""
        HubCore("own", "TV", ByteArray(32) { 5 }, persist = { saved = it() }).setLogins(listOf(login(1).toMap(), login(2).toMap() + ("shared_by" to "other-tv")))
        hubFile().parentFile!!.mkdirs(); hubFile().writeText(saved)
        app().getSharedPreferences("sync", Context.MODE_PRIVATE).edit().putString("own_hub_id", "own").putString("mode", "NONE").commit()
        val sync = SyncManager.get(app()); sync.start()
        assertEquals(listOf("aaaa01"), sync.localPool().map { it.id })
        assertEquals(listOf("aaaa02"), inHubFile())
        assertFalse("looked at again next time", app().getSharedPreferences("sync", Context.MODE_PRIVATE).getBoolean("pool_home", false))
        runCatching { sync.becomeHub() }
        assertEquals("both on the hub again", setOf("aaaa01", "aaaa02"), sync.loginLabels().map { it.id }.toSet())
        assertEquals("and only the household's in a backup", 1, sync.loginsToBackUp())
    }
}
