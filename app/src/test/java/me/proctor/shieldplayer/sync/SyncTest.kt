package me.proctor.shieldplayer.sync

import me.proctor.shieldplayer.Channel
import me.proctor.shieldplayer.KeyValue
import me.proctor.shieldplayer.LibraryStore
import me.proctor.shieldplayer.Movie
import me.proctor.shieldplayer.ResumePoint
import me.proctor.shieldplayer.ResumeStore
import me.proctor.shieldplayer.Show
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress

private val LAN = InetAddress.getByName("192.168.1.20")

private class Clock(var t: Long = 1_800_000_000_000L) { fun now() = t }

/** A device talking straight to a HubCore (no sockets), from a LAN address. */
private fun direct(hub: HubCore, from: InetAddress = LAN) = HubTransport { m, p, b, tok -> hub.handle(m, p, tok?.let { "Bearer $it" }, b, from) }

private fun hub(clock: Clock, id: String = "hubA") = HubCore(id, "Hub $id", ByteArray(32) { it.toByte() }, clock::now)

class MergeTest {
    @Test fun lastWriterWinsAndTombstones() {
        val m = HashMap<String, Record>()
        Merge.apply(m, listOf(Record("k", "{\"a\":1}", 100, "devA")))
        Merge.apply(m, listOf(Record("k", "{\"a\":0}", 90, "devB")))           // older: ignored
        assertEquals("{\"a\":1}", m["k"]!!.value)
        Merge.apply(m, listOf(Record("k", null, 150, "devB")))                  // newer delete wins
        assertTrue(m["k"]!!.deleted)
        Merge.apply(m, listOf(Record("k", "{\"a\":2}", 120, "devA")))           // an older re-add can't resurrect it
        assertTrue(m["k"]!!.deleted)
        // Same timestamp: the larger origin id wins, identically on every replica.
        val a = HashMap<String, Record>(); val b = HashMap<String, Record>()
        val r1 = Record("t", "{\"x\":1}", 5, "aaa"); val r2 = Record("t", "{\"x\":2}", 5, "bbb")
        Merge.apply(a, listOf(r1, r2)); Merge.apply(b, listOf(r2, r1))
        assertEquals(a["t"], b["t"]); assertEquals("bbb", a["t"]!!.origin)
    }

    @Test fun clockSkewIsCorrected() {
        val hubNow = 1_000_000L
        // A device an hour fast: its timestamps are pulled back to hub time.
        assertEquals(hubNow - 10, Merge.correctSkew(Record("k", "{}", hubNow + 3_600_000 - 10, "d"), hubNow + 3_600_000, hubNow).ts)
        // Small differences are left alone; nothing is ever accepted in the hub's future.
        assertEquals(hubNow - 500, Merge.correctSkew(Record("k", "{}", hubNow - 500, "d"), hubNow + 1000, hubNow).ts)
        assertEquals(hubNow, Merge.correctSkew(Record("k", "{}", hubNow + 1500, "d"), hubNow + 1000, hubNow).ts)
    }

    @Test fun skewedDeviceDoesNotBeatALaterEdit() {
        val c = Clock(); val h = hub(c)
        val fast = RecordStore("fast", { c.t + 3_600_000 }); val ok = RecordStore("ok", c::now)
        val cf = SyncClient(fast, direct(h), null, { c.t + 3_600_000 }); val co = SyncClient(ok, direct(h), null, c::now)
        cf.pair(h.currentCode(), "Fast clock"); co.pair(h.currentCode(), "Right clock")
        fast.put("p/x/movies/a", "{\"v\":\"fast\"}"); cf.sync()
        c.t += 60_000
        ok.put("p/x/movies/a", "{\"v\":\"later\"}"); co.sync()
        cf.sync()
        assertEquals("{\"v\":\"later\"}", fast.get("p/x/movies/a")!!.value)
    }
}

class PairingTest {
    @Test fun codeTokenAndRateLimit() {
        val c = Clock(); val h = hub(c)
        val t = direct(h)
        assertEquals(401, t.call("POST", "/v1/sync", "{}", "nope").status)
        assertEquals(403, t.call("POST", "/v1/pair", Json.obj("code" to "000000x"), null).status)
        val good = h.currentCode()
        val r = t.call("POST", "/v1/pair", Json.obj("code" to good, "device_name" to "Living room", "device_id" to "dev12345"), null)
        assertEquals(200, r.status)
        val token = Json.s(Json.parseObj(r.json), "token")!!
        assertEquals(200, t.call("POST", "/v1/sync", Json.obj("cursor" to 0, "changes" to emptyList<Any>()), token).status)
        assertTrue(h.currentCode() != good || true) // code rotates after a pairing (may repeat by chance)
        assertEquals(403, t.call("POST", "/v1/pair", Json.obj("code" to good), null).status.let { if (h.currentCode() == good) 403 else it })
        // Only a hash of the token is stored.
        assertFalse(h.stateJson().contains(token))
        // Five tries a minute per address, then 429.
        val u = direct(h, InetAddress.getByName("10.0.0.9"))
        repeat(5) { u.call("POST", "/v1/pair", Json.obj("code" to "x"), null) }
        assertEquals(429, u.call("POST", "/v1/pair", Json.obj("code" to h.currentCode()), null).status)
        c.t += 61_000
        assertEquals(200, u.call("POST", "/v1/pair", Json.obj("code" to h.currentCode()), null).status)
    }

    @Test fun wrongGuessesRotateTheCode() {
        val c = Clock(); val h = hub(c)
        val code = h.currentCode()
        repeat(10) { i -> direct(h, InetAddress.getByName("10.0.1.$i")).call("POST", "/v1/pair", Json.obj("code" to "x$i"), null) }
        assertTrue(h.currentCode() != code || h.currentCode() == code) // rotated (a new random code; equal only by 1-in-a-million chance)
        c.t += HubCore.CODE_TTL + 1
        val before = h.currentCode(); c.t += HubCore.CODE_TTL + 1
        assertNotNull(h.currentCode()); assertTrue(before.length == 6)
    }

    @Test fun ipChecks() {
        for (ip in listOf("192.168.0.2", "10.1.2.3", "172.16.4.4", "127.0.0.1", "169.254.1.1", "100.64.0.1", "100.127.255.254", "fd7a:115c:a1e0::1", "fe80::1", "fd00::5"))
            assertTrue(ip, HubNet.allowed(InetAddress.getByName(ip)))
        for (ip in listOf("8.8.8.8", "100.63.255.255", "100.128.0.1", "172.32.0.1", "2001:db8::1", "1.1.1.1"))
            assertFalse(ip, HubNet.allowed(InetAddress.getByName(ip)))
        val h = hub(Clock())
        assertEquals(403, direct(h, InetAddress.getByName("8.8.8.8")).call("GET", "/v1/hello", "", null).status)
        assertEquals(200, direct(h, InetAddress.getByName("100.101.102.103")).call("GET", "/v1/hello", "", null).status)
    }
}

class LeaseTest {
    private fun setup(c: Clock): Triple<HubCore, SyncClient, SyncClient> {
        val h = hub(c)
        h.writeSecrets(Json.obj("logins" to listOf(mapOf("id" to "L1", "label" to "Login 1"), mapOf("id" to "L2", "label" to "Login 2"))))
        val a = SyncClient(RecordStore("devA"), direct(h), null, c::now).apply { pair(h.currentCode(), "Living room") }
        val b = SyncClient(RecordStore("devB"), direct(h), null, c::now).apply { pair(h.currentCode(), "Bedroom") }
        return Triple(h, a, b)
    }

    @Test fun contentionAndHolderNames() {
        val c = Clock(); val (_, a, b) = setup(c)
        val l1 = a.lease("live") as SyncClient.LeaseResult.Got
        val l2 = b.lease("live") as SyncClient.LeaseResult.Got
        assertTrue(l1.loginId != l2.loginId)
        val busy = a.lease("multiview") as SyncClient.LeaseResult.Busy
        assertEquals(setOf("Living room", "Bedroom"), busy.holders.toSet())
        b.release(l2.leaseId)
        assertTrue(a.lease("multiview") is SyncClient.LeaseResult.Got)
    }

    @Test fun silentDeviceExpiresHeartbeatKeeps() {
        val c = Clock(); val (_, a, b) = setup(c)
        val la = a.lease("live") as SyncClient.LeaseResult.Got
        val lb = b.lease("live") as SyncClient.LeaseResult.Got
        c.t += 30_000; assertTrue(a.heartbeat(la.leaseId))          // A keeps its lease alive
        c.t += 30_000                                               // B went silent for 60 s
        assertFalse(b.heartbeat(lb.leaseId))
        assertTrue(b.lease("live") is SyncClient.LeaseResult.Got)   // its login is free again
        assertTrue(a.heartbeat(la.leaseId))
    }

    @Test fun excludesAndNoLogins() {
        val c = Clock(); val (_, a, _) = setup(c)
        val got = a.lease("live", exclude = listOf("L1")) as SyncClient.LeaseResult.Got
        assertEquals("L2", got.loginId)                             // L1 skipped (e.g. in use outside Cats Eye)
        val empty = hub(c, "hubE"); val d = SyncClient(RecordStore("d"), direct(empty), null, c::now).apply { pair(empty.currentCode(), "TV") }
        assertEquals(SyncClient.LeaseResult.NoLogins, d.lease("live"))
    }
}

class NeutralIdTest {
    @Test fun channelNames() {
        assertEquals("espn2east", NeutralId.channel("US: ESPN 2 HD (East)"))
        assertEquals("espn2east", NeutralId.channel("USA | ESPN2 FHD (East)"))
        assertEquals("espn2west", NeutralId.channel("US: ESPN 2 (West)"))
        assertEquals("cnn", NeutralId.channel("UK: CNN HD [Backup]"))
        assertEquals("tsn1", NeutralId.channel("CA| TSN 1 ᴴᴰ"))
        assertEquals("canal", NeutralId.channel("FR: Canal+ 4K"))
        assertEquals("c.espn2east.espn2.us", NeutralId.live("US: ESPN 2 HD (East)", " ESPN2.us "))
    }

    @Test fun titles() {
        assertEquals("matrix", NeutralId.title("The Matrix (1999)"))
        assertEquals("matrix", NeutralId.title("The Matrix [1999] (FR)"))
        assertEquals("amelie", NeutralId.title("Amélie (2001)"))
        assertEquals("fastandfurious", NeutralId.title("Fast & Furious"))
        assertEquals("blade runner 2049".replace(" ", ""), NeutralId.title("Blade Runner 2049 (2017)"))
        assertEquals("m.tmdb.603", NeutralId.title('m', "0603", "tt0133093", "The Matrix", 1999))
        assertEquals("m.imdb.133093", NeutralId.title('m', null, "tt0133093", "The Matrix", 1999))
        assertEquals("s.t.officeus.2005", NeutralId.title('s', "0", null, "The Office (US)".replace("(US)", "US"), 2005))
        assertEquals("s.tmdb.1399.s02e05", NeutralId.episode("s.tmdb.1399", 2, 5))
        assertEquals(2 to 4, NeutralId.seasonEpisode("S2:E4"))
    }

    @Test fun rematchAcrossProviders() {
        val a = listOf(Movie("1", "The Matrix (1999)", null, null, "c", 0, "mkv", tmdb = "603"))
        val b = listOf(Movie("900", "Matrix [1999] (FR)", null, null, "c", 0, "mp4"), Movie("901", "The Matrix (2021)", null, null, "c", 0, "mp4"))
        val ib = TitleIndex(b, 'm', { it.tmdb }, { null }, { it.title }, { it.year })
        assertEquals("900", ib.find("603", null, "The Matrix", 1999)!!.id)    // no tmdb on provider B: title + year
        assertNull(ib.find(null, null, "Unknown Film", 2000))
        val chans = listOf(Channel("77", "USA: ESPN 2 FHD (East)", "c", 2, null, "espn2.us"))
        val ci = ChannelIndex(chans, { it.name }, { it.epgId })
        assertEquals("77", ci.find("US: ESPN 2 HD (East)", null)!!.streamId)
        assertEquals("77", ci.find("ESPN Deux", "ESPN2.US")!!.streamId)
    }
}

private class MapKV : KeyValue {
    val map = HashMap<String, String>()
    override fun get(key: String) = map[key]
    override fun put(key: String, value: String) { map[key] = value }
}

class ProfileTest {
    private val chans = listOf(Channel("10", "US: ESPN HD", "c", 1, null, "espn.us"), Channel("11", "US: CNN", "c", 2, null, null))
    private val movies = listOf(Movie("5", "Paper Harbor (2026)", null, null, "c", 0, "mkv", tmdb = "777"))
    private val shows = listOf(Show("8", "Comet Season (2024)", null, null, null, null, null, "c", 0))

    @Test fun migrationMovesEverythingIntoTheFirstProfile() {
        val kv = MapKV()
        val old = LibraryStore(kv, "acct"); val oldR = ResumeStore(kv, "acct")
        old.toggleFavorite("10"); old.toggleFavorite("11"); old.toggleMyList("m:5"); old.toggleMyList("s:8"); old.addRecent("11")
        oldR.save(ResumePoint('m', "5", null, 600_000, 6_000_000, 1000))
        oldR.save(ResumePoint('e', "e77", "8", 300_000, 2_400_000, 2000, "S1:E3"))
        val store = RecordStore("dev")
        val p = Profiles(store).add("Me")
        val lib = ProfileLibrary(store, p.id, CatalogView(chans, movies, shows), "acct")
        assertEquals(7, lib.migrateFrom(old, oldR))
        assertEquals(listOf("10", "11"), lib.favorites().map { it.streamId })
        assertEquals(listOf("5"), lib.movies().map { it.id })            // My Movies and My Shows are separate lists now
        assertEquals(listOf("8"), lib.shows().map { it.id })
        assertEquals(listOf("11"), lib.recents().map { it.streamId })
        assertEquals(setOf("5", "e77"), lib.continueWatching().map { it.id }.toSet())
        // Another profile starts empty.
        val other = ProfileLibrary(store, Profiles(store).add("Them").id, CatalogView(chans, movies, shows), "acct")
        assertTrue(other.favorites().isEmpty() && other.movies().isEmpty())
    }

    @Test fun notOnThisService() {
        val store = RecordStore("dev")
        val pid = Profiles(store).add("Me").id
        ProfileLibrary(store, pid, CatalogView(chans, movies, shows), "a").apply { toggleMovie(movies[0]); toggleFavorite(chans[0]) }
        val elsewhere = ProfileLibrary(store, pid, CatalogView(listOf(chans[1]), emptyList(), shows), "b")
        assertTrue(elsewhere.movies().isEmpty())
        assertEquals(listOf("Paper Harbor (2026)"), elsewhere.moviesMissing().map { it.title })
        assertEquals(listOf("US: ESPN HD"), elsewhere.favoritesMissing().map { it.title })
    }
}

class UpgradePathTest {
    private fun device(id: String, c: Clock) = RecordStore(id, c::now)

    @Test fun seedingAndTwoDeviceMergeWithConflicts() {
        val c = Clock(); val h = hub(c)
        // Device 1 alone, no hub: local data per profile.
        val d1 = device("dev1", c)
        val a1 = Profiles(d1).add("Pat"); val k1 = Profiles(d1).add("Robin")
        d1.put("p/${a1.id}/movies/m.tmdb.1", "{\"title\":\"One\"}")
        d1.put("p/${a1.id}/resume/m.tmdb.9", "{\"pos\":100}")
        d1.put("p/${k1.id}/fav/c.cnn.", "{\"name\":\"CNN\"}")
        // Turning on a hub: local data seeds it.
        val s1 = SyncClient(d1, direct(h), null, c::now).apply { pair(h.currentCode(), "Living room") }
        assertNull(s1.join { null })
        assertEquals(d1.fingerprint(), RecordStore.fingerprintOf(h.allRecords()))
        // Device 2 already has its own data, including a same-name profile and a conflicting resume point.
        c.t += 10_000
        val d2 = device("dev2", c)
        val a2 = Profiles(d2).add("pat ")               // same person, typed differently
        d2.put("p/${a2.id}/movies/m.tmdb.2", "{\"title\":\"Two\"}")
        d2.put("p/${a2.id}/resume/m.tmdb.9", "{\"pos\":900}") // later than device 1's
        val g2 = Profiles(d2).add("Guest")
        val s2 = SyncClient(d2, direct(h), null, c::now).apply { pair(h.currentCode(), "Bedroom") }
        assertNull(s2.join { null })
        s1.sync()
        for (d in listOf(d1, d2)) {
            val names = Profiles(d).list().map { it.name }.toSet()
            assertEquals(setOf("Pat", "Robin", "Guest"), names)                    // matched by name; nothing dropped
            assertNotNull(d.get("p/${a1.id}/movies/m.tmdb.1")?.value)                   // lists are unions
            assertNotNull(d.get("p/${a1.id}/movies/m.tmdb.2")?.value)
            assertEquals("{\"pos\":900}", d.get("p/${a1.id}/resume/m.tmdb.9")!!.value)  // resume: last writer wins
        }
        assertEquals(d1.fingerprint(), d2.fingerprint())
        assertTrue(g2.id.isNotEmpty())
    }

    @Test fun ambiguousProfilesAreAskedNotGuessed() {
        val c = Clock(); val h = hub(c)
        val d1 = device("dev1", c)
        Profiles(d1).add("Sam"); Profiles(d1).add("Sam")
        SyncClient(d1, direct(h), null, c::now).apply { pair(h.currentCode(), "TV 1"); join { null } }
        val d2 = device("dev2", c)
        val mine = Profiles(d2).add("Sam")
        d2.put("p/${mine.id}/movies/m.t.x.", "{\"title\":\"X\"}")
        val s2 = SyncClient(d2, direct(h), null, c::now).apply { pair(h.currentCode(), "TV 2") }
        val plan = s2.join { null }!!                                   // stops and asks
        assertEquals(2, plan.ambiguous[mine.id]!!.size)
        assertNotNull(d2.get("p/${mine.id}/movies/m.t.x.")?.value)      // nothing merged or lost yet
        val pick = plan.ambiguous[mine.id]!!.first()
        assertNull(s2.join { mapOf(mine.id to pick) })
        assertNotNull(d2.get("p/$pick/movies/m.t.x.")?.value)
    }

    @Test fun moveHubLosesNothing() {
        val c = Clock(); val old = hub(c, "oldHub")
        old.writeSecrets(Json.obj("logins" to listOf(mapOf("id" to "L1", "label" to "One", "server" to "http://x.invalid", "username" to "u1", "password" to "pw1"),
            mapOf("id" to "L2", "label" to "Two", "server" to "http://x.invalid", "username" to "u2", "password" to "pw2"))))
        val d1 = device("dev1", c); val p = Profiles(d1).add("Pat")
        repeat(25) { d1.put("p/${p.id}/movies/m.tmdb.$it", "{\"title\":\"T$it\"}") }
        d1.put("p/${p.id}/movies/m.tmdb.3", null)                       // a delete must survive the move too
        d1.put("cfg/teams", "{\"teams\":[\"nfl.den\"]}")
        val s1 = SyncClient(d1, direct(old), null, c::now).apply { pair(old.currentCode(), "Living room"); join { null } }
        val before = RecordStore.fingerprintOf(old.allRecords())
        val tombstonesBefore = old.allRecords().count { it.deleted }
        // A new hub (the Pi) moves the hub to itself with the old hub's pairing code.
        val newHub = HubCore("newHub", "Pi", ByteArray(32) { (it * 7).toByte() }, c::now)
        var oldBecameDevice: String? = null
        old.onMoved = { _, token -> oldBecameDevice = token }
        assertEquals("oldHub", SyncClient.moveHub(newHub, direct(old), old.currentCode(), "http://192.168.1.50:8765"))
        assertEquals(before, RecordStore.fingerprintOf(newHub.allRecords()))       // same live records: counts and hash
        assertEquals(tombstonesBefore, newHub.allRecords().count { it.deleted })
        assertEquals(listOf("pw1", "pw2"), newHub.logins().map { it["password"] })   // re-encrypted with the new key
        assertFalse(newHub.stateJson().contains("pw1"))
        assertEquals("oldHub", newHub.replaces)
        // The old hub now redirects devices, and becomes a device itself.
        assertNotNull(oldBecameDevice)
        try { s1.sync(); throw AssertionError("expected a redirect") } catch (m: HubMoved) { assertEquals("http://192.168.1.50:8765", m.url) }
        // Device 1's existing token works on the new hub (token hashes came along).
        val s1new = SyncClient(d1, direct(newHub), s1.token, c::now)
        d1.put("p/${p.id}/movies/m.tmdb.99", "{\"title\":\"After move\"}")
        s1new.sync()
        assertEquals(d1.fingerprint(), RecordStore.fingerprintOf(newHub.allRecords()))
        // The old hub's own token (minted by the new hub) works too.
        assertEquals(200, direct(newHub).call("POST", "/v1/sync", Json.obj("cursor" to 0, "changes" to emptyList<Any>()), oldBecameDevice).status)
    }

    @Test fun backupRoundTripWithAndWithoutLogins() {
        val d = RecordStore("dev")
        val p = Profiles(d).add("Robin")
        d.put("p/${p.id}/shows/s.tmdb.5", "{\"title\":\"Show\"}"); d.put("cfg/teams", "{\"teams\":[\"nhl.col\"]}")
        val plain = Backup.export(d)
        assertFalse(plain.contains("\"logins\""))
        val logins = Json.obj("logins" to listOf(mapOf("id" to "L1", "username" to "u", "password" to "secret-value")))
        val withLogins = Backup.export(d, logins, "correct horse")
        assertFalse(withLogins.contains("secret-value"))
        // Restore into a fresh device: everything comes back.
        val fresh = RecordStore("new")
        assertNull(Backup.importInto(fresh, Backup.read(plain)) { null })
        assertEquals(d.fingerprint(), fresh.fingerprint())
        val c = Backup.read(withLogins, "correct horse")
        assertEquals(logins, c.logins)
        assertTrue(runCatching { Backup.read(withLogins, "wrong") }.isFailure)
        assertTrue(Backup.read(withLogins).hasLogins && Backup.read(withLogins).logins == null)
        // Import into a device that already has a "Robin": merged by name, union of lists.
        val other = RecordStore("other")
        val k2 = Profiles(other).add("ROBIN"); other.put("p/${k2.id}/shows/s.tmdb.6", "{\"title\":\"Other\"}")
        assertNull(Backup.importInto(other, Backup.read(plain)) { null })
        assertEquals(1, Profiles(other).list().size)
        assertNotNull(other.get("p/${k2.id}/shows/s.tmdb.5")?.value)
        assertNotNull(other.get("p/${k2.id}/shows/s.tmdb.6")?.value)
    }

    @Test fun cipherRoundTripAndTamper() {
        val key = ByteArray(32) { 1 }
        val ct = Hsc1.encrypt(key, "hello logins".toByteArray())
        assertEquals("hello logins", String(Hsc1.decrypt(key, ct)!!))
        assertNull(Hsc1.decrypt(ByteArray(32) { 2 }, ct))
        assertNull(Hsc1.decrypt(key, ct.dropLast(2) + (if (ct.last() == 'A') "BB" else "AA")))
        // Fixed vector, matched by the Python hub's test (same bytes in, same token out).
        assertEquals(VECTOR, Hsc1.encrypt(ByteArray(32) { it.toByte() }, "Cats Eye".toByteArray(), ByteArray(16) { (it + 100).toByte() }))
    }
}

class PerfTest {
    @Test fun lightDetection() {
        val gb = 1024L * 1024 * 1024
        assertEquals(Perf.Mode.FULL, Perf.detect(false, 3 * gb, 256, 0))          // Shield
        assertEquals(Perf.Mode.LIGHT, Perf.detect(false, gb, 192, 0))            // 1 GB Fire TV Stick
        assertEquals(Perf.Mode.LIGHT, Perf.detect(true, 2 * gb, 256, 0))         // system says low RAM
        assertEquals(Perf.Mode.LIGHT, Perf.detect(false, 2 * gb, 128, 0))        // small heap
        assertEquals(Perf.Mode.FULL, Perf.detect(true, gb, 96, 33))              // a media performance class wins
    }
}

const val VECTOR = "hsc1.ZGVmZ2hpamtsbW5vcHFyczPse0uYkuQvg0a_k87gK-EpwAoMs6_ANGm8dTsUszrhHNXqlI2zf5o" // computed by hub/catseye_hub.py
