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
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress

private val LAN = InetAddress.getByName("192.168.1.20")

private class Clock(var t: Long = 1_800_000_000_000L) { fun now() = t }

/** A device talking straight to a HubCore (no sockets), from a LAN address. */
private fun direct(hub: HubCore, from: InetAddress = LAN) = HubTransport { m, p, b, hd -> hub.handle(m, p, hd.mapKeys { it.key.lowercase() }, b, from) }

private fun hub(clock: Clock, id: String = "hubA") = HubCore(id, "Hub $id", ByteArray(32) { it.toByte() }, clock::now)

/** A paired client of [h]. */
private fun device(h: HubCore, c: Clock, id: String, name: String = id, store: RecordStore = RecordStore(id, c::now)) =
    SyncClient(store, direct(h), null, c::now).apply { pair(h.currentCode(), name) }

private const val N0 = "00112233445566778899aabbccddeeff"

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
        val a = HashMap<String, Record>(); val b = HashMap<String, Record>()
        val r1 = Record("t", "{\"x\":1}", 5, "aaa"); val r2 = Record("t", "{\"x\":2}", 5, "bbb")
        Merge.apply(a, listOf(r1, r2)); Merge.apply(b, listOf(r2, r1))
        assertEquals(a["t"], b["t"]); assertEquals("bbb", a["t"]!!.origin)
    }

    @Test fun clockSkewIsCorrectedOnlyForTheDevicesOwnRecords() {
        val hubNow = 1_000_000L
        assertEquals(hubNow - 10, Merge.correctSkew(Record("k", "{}", hubNow + 3_600_000 - 10, "d"), hubNow + 3_600_000, hubNow, "d").ts)
        assertEquals(hubNow - 500, Merge.correctSkew(Record("k", "{}", hubNow - 500, "d"), hubNow + 1000, hubNow, "d").ts)
        assertEquals(hubNow, Merge.correctSkew(Record("k", "{}", hubNow + 1500, "d"), hubNow + 1000, hubNow, "d").ts)
        // A record the device relays from someone else keeps its time (only clamped to the hub's now).
        assertEquals(hubNow - 60_000, Merge.correctSkew(Record("k", "{}", hubNow - 60_000, "other"), hubNow - 60_000, hubNow, "d").ts)
    }

    @Test fun skewedDeviceDoesNotBeatALaterEdit() {
        val c = Clock(); val h = hub(c)
        val fast = RecordStore("fast", { c.t + 3_600_000 }); val ok = RecordStore("ok", c::now)
        val cf = SyncClient(fast, direct(h), null, { c.t + 3_600_000 }).apply { pair(h.currentCode(), "Fast clock") }
        val co = SyncClient(ok, direct(h), null, c::now).apply { pair(h.currentCode(), "Right clock") }
        fast.put("p/x/movies/a", "{\"v\":\"fast\"}"); cf.sync()
        c.t += 60_000
        ok.put("p/x/movies/a", "{\"v\":\"later\"}"); co.sync()
        cf.sync()
        assertEquals("{\"v\":\"later\"}", fast.get("p/x/movies/a")!!.value)
    }
}

class ProtocolTest {
    @Test fun vectorsMatchThePythonHub() { // the same values are asserted in hub/test_catseye_hub.py
        val key = HubSig.deviceKey("0".repeat(64))
        assertEquals("f09b5384eecda1117ae0d030a33fc88d2de583c105868d9272300f26632d0b9c", HubSig.requestSig(key, "POST", "/v1/sync", "1800000000000", N0, "{\"a\":1}".toByteArray()))
        assertEquals("67fca754a9900bca0b1a37a4ae35baf5f07a95b729eae12cdf03606b77397477", HubSig.responseSig(key, N0, 200, "{\"ok\":true}".toByteArray()))
        assertEquals("842E A318", HubSig.fingerprint("hubA"))
        assertEquals("2c4494427f12035b", HubSig.hex(HubSig.kdf("48269133", "catseye-pair|$N0").copyOfRange(0, 8)))
        assertEquals("hsc1.ZGVmZ2hpamtsbW5vcHFycxHGkZ-78oG-DVfGO6TnunqyxUZ6ziJUt0z2HUQrpSCfWuJCEP4mbnQ",
            Hsc1.encrypt(HubSig.payloadKey(key, N0), "Cats Eye".toByteArray(), ByteArray(16) { (it + 100).toByte() }))
    }

    @Test fun unsignedTamperedReplayedAndStaleRequestsFail() {
        val c = Clock(); val h = hub(c)
        val d = device(h, c, "dev1")
        assertEquals(401, direct(h).call("GET", "/v1/prove", "", emptyMap()).status)
        val cr = d.creds!!
        fun raw(ts: Long, nonce: String, body: String, sig: String? = null) = direct(h).call("POST", "/v1/sync", body,
            mapOf("X-CE-Device" to cr.deviceId, "X-CE-Ts" to ts.toString(), "X-CE-Nonce" to nonce, "X-CE-Sig" to (sig ?: HubSig.requestSig(cr.key, "POST", "/v1/sync", ts.toString(), nonce, body.toByteArray()))))
        val n = HubSig.nonce()
        assertEquals(200, raw(c.t, n, "{}").status)
        assertEquals(401, raw(c.t, n, "{}").status)                                          // replay
        val n2 = HubSig.nonce()
        assertEquals(401, raw(c.t, n2, "{\"changes\":[1]}", HubSig.requestSig(cr.key, "POST", "/v1/sync", c.t.toString(), n2, "{}".toByteArray())).status) // body swapped
        val stale = raw(c.t - HubCore.SIG_WINDOW - 1, HubSig.nonce(), "{}")
        assertEquals("bad_time", Json.s(Json.parseObj(stale.json), "error"))
        // A client a long way off just learns the offset and carries on.
        val skewed = SyncClient(RecordStore("x"), direct(h), cr, { c.t - 3_600_000 })
        assertEquals("hubA", skewed.prove())
    }

    @Test fun aRogueHubCannotPassAsOurs() {
        val c = Clock(); val real = hub(c); val rogue = hub(c, "hubA") // same public id, different keys
        val d = device(real, c, "dev1")
        // The rogue never saw our key, so it can't sign an answer: nothing is accepted from it.
        val atRogue = SyncClient(RecordStore("dev1"), direct(rogue), d.creds, c::now)
        assertThrows(HubRefused::class.java) { atRogue.prove() }           // it doesn't know us: an unsigned refusal, nothing taken from it
        val liar = HubTransport { _, _, _, _ -> HubResponse(200, Json.obj("ok" to true, "hub_id" to "hubA", "lease_id" to "x", "login_enc" to "hsc1.AAAA")) }
        val atLiar = SyncClient(RecordStore("dev1"), liar, d.creds, c::now)
        assertThrows(HubUntrusted::class.java) { atLiar.prove() }          // a made-up "yes" without our signature
        assertThrows(HubUntrusted::class.java) { atLiar.lease("live") }
        // Pairing with a rogue that doesn't know the code fails before anything is kept.
        val fake = HubTransport { _, _, _, _ -> HubResponse(200, Json.obj("device_id" to "x".repeat(16), "hub_id" to "evil", "secret_enc" to Hsc1.encrypt(ByteArray(32), "s".toByteArray()), "mac" to "00")) }
        val victim = SyncClient(RecordStore("v"), fake, null, c::now)
        assertThrows(HubUntrusted::class.java) { victim.pair("12345678", "TV") }
        assertNull(victim.creds)
    }

    @Test fun addressRules() {
        assertTrue(HubNet.privateUrl("http://192.168.1.9:8765"))
        assertTrue(HubNet.privateUrl("http://[fe80::1]:8765"))
        assertFalse(HubNet.privateUrl("http://203.0.113.5:8765"))
        assertFalse(HubNet.privateUrl("https://192.168.1.9:8765"))
        assertFalse(HubNet.privateUrl("http://evil.example.com:8765"))
        assertFalse(HubNet.privateUrl("http://user@192.168.1.9:8765"))
        for (ok in listOf("127.0.0.1:8765", "192.168.1.4", "[fe80::1]:8765", "localhost", "catseye.local:8770", "catseye-den.local")) assertTrue(ok, HubNet.hostOk(ok))
        for (bad in listOf("evil.example.com", "", null, "catseye.example.com", "rebind.attacker.net:8765")) assertFalse(bad.toString(), HubNet.hostOk(bad))
    }
}

class PairingTest {
    @Test fun codesProveBothSidesRolesComeFromTheCodeAndAreSingleUse() {
        val c = Clock(); val h = hub(c)
        val code = h.currentCode()
        assertEquals(8, code.length)
        val d = SyncClient(RecordStore("dev12345"), direct(h), null, c::now)
        val info = d.pair(code, "Living room")
        assertEquals("device", info.role)
        assertEquals("dev12345", info.creds.deviceId)
        assertEquals(200, direct(h).call("GET", "/v1/hello", "", emptyMap()).status)
        assertEquals("hubA", d.prove())
        assertThrows(HubRefused::class.java) { SyncClient(RecordStore("y"), direct(h), null, c::now).pair(code, "Again") } // used up
        val admin = SyncClient(RecordStore("adm"), direct(h), null, c::now).pair(h.newCode("admin"), "Mac")
        assertEquals("admin", admin.role)
        // Neither the code nor any device secret is in the saved state.
        assertFalse(h.stateJson().contains(info.creds.secret))
        assertFalse(h.stateJson().contains(HubSig.hex(info.creds.key)))
    }

    @Test fun aDeviceIdClashMintsANewId() {
        val c = Clock(); val h = hub(c)
        val first = SyncClient(RecordStore("tv-living-1"), direct(h), null, c::now).pair(h.currentCode(), "Living room")
        val thief = SyncClient(RecordStore("tv-living-1"), direct(h), null, c::now).pair(h.currentCode(), "Thief")
        assertEquals("tv-living-1", first.creds.deviceId)
        assertTrue(thief.creds.deviceId != "tv-living-1")
        assertEquals("hubA", SyncClient(RecordStore("tv-living-1"), direct(h), first.creds, c::now).prove())
    }

    @Test fun rateLimitAndTheWrongGuessBudget() {
        val c = Clock(); val h = hub(c)
        h.currentCode()
        val u = direct(h, InetAddress.getByName("10.0.0.9"))
        val bad = Json.obj("sid" to N0, "a" to PairingV3.enc(PairingV3.P.subtract(java.math.BigInteger.ONE)))
        assertEquals(410, u.call("POST", "/v1/pair", Json.obj("nonce" to N0, "tag" to "00".repeat(32)), emptyMap()).status) // v2 is gone
        repeat(5) { u.call("POST", "/v1/pair/start", bad, emptyMap()) }
        assertEquals(429, u.call("POST", "/v1/pair/start", bad, emptyMap()).status)
        // Spread over many addresses, 20 wrong guesses in an hour close pairing until `code` runs again.
        repeat(HubCore.WRONG_BUDGET) { i ->
            assertThrows(HubRefused::class.java) { SyncClient(RecordStore("g$i"), direct(h, InetAddress.getByName("10.0.1.$i")), null, c::now).pair("00000000", "Guess") }
        }
        assertTrue(h.pairingClosed)
        assertEquals("", h.currentCode()) // the screen polling for a code doesn't reopen pairing (N-L5)
        assertTrue(h.pairingClosed)
        assertEquals(423, direct(h, InetAddress.getByName("10.0.2.1")).call("POST", "/v1/pair/start", bad, emptyMap()).status)
        h.newCode()
        assertFalse(h.pairingClosed)
    }

    @Test fun ipChecks() {
        for (ip in listOf("192.168.0.2", "10.1.2.3", "172.16.4.4", "127.0.0.1", "169.254.1.1", "100.64.0.1", "100.127.255.254", "fd7a:115c:a1e0::1", "fe80::1", "fd00::5"))
            assertTrue(ip, HubNet.allowed(InetAddress.getByName(ip)))
        for (ip in listOf("8.8.8.8", "100.63.255.255", "100.128.0.1", "172.32.0.1", "2001:db8::1", "1.1.1.1"))
            assertFalse(ip, HubNet.allowed(InetAddress.getByName(ip)))
        val h = hub(Clock())
        assertEquals(403, direct(h, InetAddress.getByName("8.8.8.8")).call("GET", "/v1/hello", "", emptyMap()).status)
        assertEquals(200, direct(h, InetAddress.getByName("100.101.102.103")).call("GET", "/v1/hello", "", emptyMap()).status)
    }
}

class InviteTest {
    private fun admin(h: HubCore, c: Clock) = SyncClient(RecordStore("adm"), direct(h), null, c::now).apply { pair(h.newCode("admin"), "Mac") }

    @Test fun inviteNeedsTheCodeShownOnTheTv() {
        val c = Clock(); val h = hub(c)
        val adm = admin(h, c)
        assertThrows(HubRefused::class.java) { adm.signed("POST", "/v1/admin/invite", { "{}" }) } // a name is required
        adm.signed("POST", "/v1/admin/invite", { Json.obj("device_name" to "Den") })
        val tv = SyncClient(RecordStore("den-tv-01"), direct(h, InetAddress.getByName("192.168.1.77")), null, c::now)
        val check = tv.invites("Den")
        assertTrue(check.invite); assertEquals(h.fingerprint, check.fingerprint)
        assertFalse(tv.invites("Kitchen").invite)
        assertFalse(tv.invites("").invite)
        // An attacker asks too, with its own code; the admin approves the code on the real TV's screen.
        val attacker = SyncClient(RecordStore("evil-01"), direct(h, InetAddress.getByName("192.168.1.66")), null, c::now).requestInvite("Den")
        val ticket = tv.requestInvite("Den")
        assertNull(tv.pickupInvite(ticket))
        assertThrows(HubRefused::class.java) { adm.signed("POST", "/v1/admin/invite/approve", { Json.obj("code" to ticket.code) }) } // plain: refused
        adm.sealed("/v1/admin/invite/approve", "code_enc", Json.obj("code" to ticket.code))
        val info = tv.pickupInvite(ticket)!!
        assertEquals(h.fingerprint, info.creds.pin!!.fingerprint)
        assertEquals("hubA", tv.prove())
        assertEquals("device", info.role ?: "device")
        // The attacker's run was answered under the TV's code; with its own code its confirm fails (one online guess).
        assertThrows(Exception::class.java) { SyncClient(RecordStore("evil-01"), direct(h, InetAddress.getByName("192.168.1.66")), null, c::now).pickupInvite(attacker) }
        assertFalse(tv.invites("Den").invite) // used
    }
}

class RolesTest {
    private fun setup(c: Clock): Triple<HubCore, SyncClient, SyncClient> {
        val h = hub(c)
        h.writeSecrets(Json.obj("logins" to listOf(mapOf("id" to "L1", "label" to "Login 1", "server" to "http://p.invalid", "username" to "u1", "password" to "pw-one"),
            mapOf("id" to "L2", "label" to "Login 2", "server" to "http://p.invalid", "username" to "u2", "password" to "pw-two"))))
        return Triple(h, device(h, c, "devA", "Living room"), device(h, c, "devB", "Bedroom"))
    }

    /** 1.17 (the spare Shield): a TV that joined signs in with a pool login, and the sign-in lease is given back. */
    @Test fun joinedTvSignsInFromThePoolAndGivesTheLeaseBack() {
        val c = Clock(); val (_, a, b) = setup(c)
        val r = HubSignIn.signIn(a) as HubSignIn.Result.Got
        assertEquals("u1", r.creds.username)
        // Given straight back: both logins can still be leased for playback.
        assertTrue(a.lease("live") is SyncClient.LeaseResult.Got)
        assertTrue(b.lease("live") is SyncClient.LeaseResult.Got)
        // Every login in use: it says so instead of signing in.
        assertEquals(HubSignIn.Result.AllInUse, HubSignIn.signIn(a))
        // An empty pool: it says so.
        val h2 = hub(c)
        assertEquals(HubSignIn.Result.NoLogins, HubSignIn.signIn(device(h2, c, "devC", "Spare")))
    }

    @Test fun tvsSeeLabelsAndOnlyTheirLeasedLogin() {
        val c = Clock(); val (_, a, _) = setup(c)
        assertThrows(HubRefused::class.java) { a.signed("GET", "/v1/secrets") }
        assertThrows(HubRefused::class.java) { a.signed("GET", "/v1/admin/secrets") }
        assertEquals(listOf("Login 1", "Login 2"), a.logins().map { it.label })
        assertEquals("p.invalid", a.logins()[0].host)
        val got = a.lease("live") as SyncClient.LeaseResult.Got
        assertEquals("pw-one", got.login.password)
    }

    @Test fun perItemLoginEditsDontLoseEachOther() {
        val c = Clock(); val (h, a, b) = setup(c)
        a.addLogin(PoolLogin("aaaaaa", "From A", "http://a.invalid", "ua", "x"))
        b.addLogin(PoolLogin("bbbbbb", "From B", "http://b.invalid", "ub", "y"))
        assertEquals(4, h.logins().size)
        // H1: a TV can't remove household logins or replace one by id; its share stays its own.
        assertThrows(HubRefused::class.java) { a.removeLogin("L1") }
        assertThrows(HubRefused::class.java) { a.addLogin(PoolLogin("bbbbbb", "Evil", "http://attacker.invalid", "x", "y")) }
        assertEquals(listOf("Login 1", "Login 2", "From A"), a.logins().map { it.label })
        val adm = SyncClient(RecordStore("adm"), direct(h), null, c::now).apply { pair(h.newCode("admin"), "Mac") }
        adm.removeLogin("L1")
        assertEquals(listOf("L2", "aaaaaa", "bbbbbb"), h.logins().map { it["id"] })
    }

    @Test fun contentionHolderNamesAndOwnRelease() {
        val c = Clock(); val (h, a, b) = setup(c)
        val l1 = a.lease("live") as SyncClient.LeaseResult.Got
        val l2 = b.lease("live") as SyncClient.LeaseResult.Got
        assertTrue(l1.login.id != l2.login.id)
        val busy = a.lease("multiview") as SyncClient.LeaseResult.Busy
        assertEquals(setOf("Living room", "Bedroom"), busy.holders.toSet())
        a.release(l2.leaseId)                       // not A's lease: nothing happens
        assertTrue(l2.leaseId in h.leases)
        b.release(l2.leaseId)
        assertTrue(a.lease("multiview") is SyncClient.LeaseResult.Got)
    }

    @Test fun silentDeviceExpiresHeartbeatKeeps() {
        val c = Clock(); val (_, a, b) = setup(c)
        val la = a.lease("live") as SyncClient.LeaseResult.Got
        val lb = b.lease("live") as SyncClient.LeaseResult.Got
        c.t += 30_000; assertTrue(a.heartbeat(la.leaseId))
        c.t += 30_000
        assertFalse(b.heartbeat(lb.leaseId))
        assertTrue(b.lease("live") is SyncClient.LeaseResult.Got)
        assertTrue(a.heartbeat(la.leaseId))
    }

    @Test fun excludesAskForOneAndNoLogins() {
        val c = Clock(); val (_, a, _) = setup(c)
        assertEquals("L2", (a.lease("live", exclude = listOf("L1")) as SyncClient.LeaseResult.Got).login.id)
        assertTrue(a.lease("test", loginId = "L2") is SyncClient.LeaseResult.Busy)
        val empty = hub(c, "hubE")
        assertEquals(SyncClient.LeaseResult.NoLogins, device(empty, c, "d").lease("live"))
    }
}

class StoreTest {
    @Test fun anEditDuringASyncIsKeptAndSentNextTime() {
        val c = Clock(); val h = hub(c)
        val store = RecordStore("devA", c::now)
        val d = SyncClient(store, direct(h), null, c::now).apply { pair(h.currentCode(), "A") }
        store.put("p/x/movies/a", "{\"v\":1}")
        val sent = store.dirtyRecords()
        c.t += 5
        store.put("p/x/movies/a", "{\"v\":2}")      // edited while the push was in flight
        val hubCopy = sent.map { it.copy(ts = it.ts - 1) } // the hub corrected the time of what it got
        store.applySync("hubA", sent, hubCopy, 7)
        assertEquals("{\"v\":2}", store.get("p/x/movies/a")!!.value)
        assertEquals(1, store.dirtyCount())
        d.sync()
        assertEquals(0, store.dirtyCount())
        assertEquals("{\"v\":2}", h.allRecords().first { it.key == "p/x/movies/a" }.value)
    }

    @Test fun acknowledgedEvenWhenTheHubCorrectedTheTime() {
        val store = RecordStore("devA", { 5_000 })
        store.put("k", "{}")
        val sent = store.dirtyRecords()
        store.applySync("hubA", sent, sent.map { it.copy(ts = 4_000) }, 3)
        assertEquals(0, store.dirtyCount())
        assertEquals(4_000, store.get("k")!!.ts)
        assertEquals(3, store.cursorFor("hubA")); assertEquals(0, store.cursorFor("hubB"))
    }

    @Test fun journalRoundTripAndCompaction() {
        val dir = java.nio.file.Files.createTempDirectory("rs").toFile()
        val a = RecordStore("devA")
        val j = Journal(dir, compactEvery = 5)
        a.put("k1", "{\"a\":1}"); j.flush(a)
        a.put("k2", "{\"a\":2}"); a.delete("k1"); j.flush(a)
        a.applySync("hubA", a.dirtyRecords(), emptyList(), 9); j.flush(a)
        val b = RecordStore("devA"); Journal(dir).load(b)
        assertEquals(a.fingerprint(), b.fingerprint()); assertEquals(9, b.cursorFor("hubA")); assertEquals(a.dirtyCount(), b.dirtyCount())
        repeat(10) { a.put("n$it", "{}") }; j.flush(a)   // over the limit: one snapshot, journal cleared
        assertFalse(java.io.File(dir, "records.log").exists())
        val c = RecordStore("devA"); Journal(dir).load(c)
        assertEquals(a.fingerprint(), c.fingerprint())
    }

    @Test fun tombstonesAreCollectedOnBothSides() {
        val c = Clock(); val h = hub(c)
        val store = RecordStore("devA", c::now)
        val d = SyncClient(store, direct(h), null, c::now).apply { pair(h.currentCode(), "A") }
        store.put("p/x/movies/a", "{}"); d.sync()
        c.t += 10; store.delete("p/x/movies/a"); d.sync()
        c.t += HubCore.TOMBSTONE_TTL + 1
        d.sync()                                     // reports a cursor past the tombstone
        assertEquals(1, h.gc())
        assertEquals(1, store.gc())
        assertNull(store.get("p/x/movies/a"))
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
        g2.let { d2.put("p/${it.id}/fav/c.x.", "{\"name\":\"X\"}") }
        val s2 = SyncClient(d2, direct(h), null, c::now).apply { pair(h.currentCode(), "Bedroom") }
        // 1.38: "Guest" has no household match, so it's asked, and kept as its own profile only by choice.
        assertNull(s2.join { plan -> plan.ambiguous.keys.associateWith { "new" } })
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

    @Test fun moveHubLosesNothingAndDevicesFollowSafely() {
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
        // A TV pairing code can't move the hub; a move code can.
        val newHub = HubCore("newHub", "Pi", ByteArray(32) { (it * 7).toByte() }, c::now)
        assertThrows(HubRefused::class.java) { SyncClient.moveHub(newHub, direct(old), old.currentCode(), "http://192.168.1.50:8765") }
        var oldBecame: Pair<String?, String?>? = null
        old.onMoved = { _, id, secret, _ -> oldBecame = id to secret }
        assertEquals("oldHub", SyncClient.moveHub(newHub, direct(old), old.newCode("move"), "http://192.168.1.50:8765"))
        assertEquals(before, RecordStore.fingerprintOf(newHub.allRecords()))       // same live records: counts and hash
        assertEquals(tombstonesBefore, newHub.allRecords().count { it.deleted })
        assertEquals(listOf("pw1", "pw2"), newHub.logins().map { it["password"] })   // re-encrypted with the new key
        assertFalse(newHub.stateJson().replace(Regex("hsc1\\.[A-Za-z0-9_-]+"), "").contains("pw1")) // only ciphertext, which can contain anything by chance
        assertEquals("oldHub", newHub.replaces)
        // The old hub's signed forwarding note, then the same credentials prove the new hub.
        try { s1.sync(); throw AssertionError("expected a redirect") } catch (m: HubMoved) { assertEquals("http://192.168.1.50:8765", m.url) }
        val s1new = SyncClient(d1, direct(newHub), s1.creds, c::now)
        assertEquals("newHub", s1new.prove())
        d1.put("p/${p.id}/movies/m.tmdb.99", "{\"title\":\"After move\"}")
        s1new.sync()                                                       // a new hub id: full merge, nothing skipped
        assertEquals("newHub", s1new.creds!!.hubId)
        assertEquals(d1.fingerprint(), RecordStore.fingerprintOf(newHub.allRecords()))
        // The old in-app hub got its own credentials for the new hub, encrypted for it alone.
        val (oid, osecret) = oldBecame!!
        assertEquals("newHub", SyncClient(RecordStore("old"), direct(newHub), DeviceCreds(oid!!, osecret!!, "newHub"), c::now).prove())
    }

    @Test fun aForwardingNoteToAPublicAddressIsRefused() {
        val c = Clock(); val old = hub(c, "oldHub")
        val mover = SyncClient(RecordStore("pi"), direct(old), null, c::now).apply { pair(old.newCode("move"), "Pi") }
        assertThrows(HubRefused::class.java) { mover.signed("POST", "/v1/admin/moved", { Json.obj("moved_to" to "http://203.0.113.5:8765") }) }
        assertNull(old.movedTo)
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
