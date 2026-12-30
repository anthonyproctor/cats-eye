package me.proctor.shieldplayer.cloud

import me.proctor.shieldplayer.BuildConfig
import me.proctor.shieldplayer.ErrorLog
import me.proctor.shieldplayer.cloud.GoogleSignIn.Outcome
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File

/** Sign-in and Drive through the real request code, against [FakeGoogle] on this machine. */
class GoogleTest {
    /** Made up, and packed the way the real files are. */
    private fun made(n: Int) = java.io.ByteArrayOutputStream().also { o -> java.util.zip.GZIPOutputStream(o).use { it.write("$n: ${"A made-up line. ".repeat(20)}".toByteArray()) } }.toByteArray()
    private val g = FakeGoogle()
    private val vault = MemoryVault()
    private var t = 1_000_000L
    private val slept = ArrayList<Long>()
    private val times = ArrayList<Long>()
    private fun signIn(id: String = FakeGoogle.ID) = GoogleSignIn(id, FakeGoogle.SECRET, http(), vault, { t }, { slept += it; t += it })
    private fun http() = GoogleHttp(g.url, g.url, { time, took -> assertTrue("$took", took in 0..20_000); times += time })
    private fun drive(): GoogleDrive = signIn().let { s -> vault.kept[GoogleSignIn.REFRESH] = g.refresh; GoogleDrive(s, http()) }
    private inline fun <reified E : CloudError> fails(f: () -> Unit): E {
        try { f() } catch (e: CloudError) { assertTrue("${e.kind}", e is E); assertEquals("only the kind's name", e.kind, e.message); return e as E }
        fail("should have failed"); throw AssertionError()
    }
    @After fun stop() = g.close()

    // ---------------------------------------------------------------- signing in

    @Test fun aCodeThenWaitingThenYes() {
        val s = signIn()
        val c = s.start()
        assertEquals("GQVQ-JKEC", c.userCode); assertEquals("https://www.google.com/device", c.address)
        g.say("token", FakeGoogle.PENDING, FakeGoogle.PENDING, FakeGoogle.SLOW_DOWN, FakeGoogle.PENDING)
        assertEquals(Outcome.DONE, s.await(c))
        assertEquals("5 s more after slow down, for good", listOf(5_000L, 5_000L, 5_000L, 10_000L, 10_000L), slept)
        assertEquals(g.refresh, vault.kept[GoogleSignIn.REFRESH]); assertTrue(s.signedIn)
        assertFalse("the short token stays in memory", vault.kept.values.any { g.access in it })
        val first = g.asked.first()
        assertEquals("only the app's own files are asked for, with the one Drive permission Google's server gives a TV", "https://www.googleapis.com/auth/drive.file", first.form["scope"]); assertEquals(FakeGoogle.ID, first.form["client_id"]); assertNull(first.form["client_secret"])
        assertEquals("urn:ietf:params:oauth:grant-type:device_code", g.asked.last().form["grant_type"])
        assertEquals("a fresh token isn't asked for twice", g.access, s.token()); assertEquals(6, g.asked.size)
    }

    @Test fun theCodeIsShownExactlyAsSent() {
        g.userCode = "wWwW-mMmM-wWwWw"
        assertEquals("wWwW-mMmM-wWwWw", signIn().start().userCode)
    }

    @Test fun everyWayItCanEnd() {
        fun said(status: Int, e: String) = FakeGoogle.Say(status, "{\"error\":\"$e\",\"error_description\":\"private words\"}")
        for ((a, want) in listOf(FakeGoogle.DENIED to Outcome.PRESSED_NO, FakeGoogle.INVALID_GRANT to Outcome.RAN_OUT, said(400, "admin_policy_enforced") to Outcome.WORK_ACCOUNT,
            said(403, "org_internal") to Outcome.WRONG_ACCOUNT, said(400, "client_user_mismatch") to Outcome.WRONG_ACCOUNT, said(401, "invalid_client") to Outcome.NOT_AVAILABLE)) {
            g.say("token", FakeGoogle.PENDING, a); val s = signIn()
            assertEquals(want, s.await(s.start())); assertTrue("nothing kept", vault.kept.isEmpty())
        }
        assertEquals("You pressed No on your phone. Nothing was connected.", CloudCopy.signIn(Outcome.PRESSED_NO))
    }

    @Test fun theCodeRunsOut() {
        g.allowed = false; val s = signIn()
        assertEquals(Outcome.RAN_OUT, s.await(s.start()))
        assertTrue("half an hour, no more", slept.sum() in 1_790_000L..1_800_000L)
    }

    @Test fun theWiFiBlinksWhileWaiting() {
        val s = signIn(); val c = s.start()
        g.say("token", FakeGoogle.Say(503, "busy", "text/plain"), FakeGoogle.HOTEL, FakeGoogle.PENDING)
        assertEquals(Outcome.DONE, s.await(c))
    }

    @Test fun theFoldersPermissionLeftUnticked() {
        g.scope = "openid https://www.googleapis.com/auth/userinfo.email"
        val s = signIn(); assertEquals(Outcome.NO_FOLDER, s.await(s.start())); assertTrue(vault.kept.isEmpty())
    }

    @Test fun aVaultThatCantKeepItIsSaid() { vault.works = false; val s = signIn(); assertEquals(Outcome.NOT_KEPT, s.await(s.start())) }

    @Test fun cancelStopsIt() {
        // The interrupt lost on the way, as Android's HTTP code does: only the flag says so.
        g.allowed = false; var stopped = false
        val s = GoogleSignIn(FakeGoogle.ID, FakeGoogle.SECRET, http(), vault, { t }, { slept += it; t += it; if (slept.size == 3) stopped = true })
        assertEquals(Outcome.CANCELLED, s.await(s.start()) { stopped }); assertEquals("nothing asked after it", 3, g.asked.size)
        // Pressed while Google's yes is on its way back.
        g.allowed = true; var coming = false
        val h = GoogleHttp(g.url, g.url, { _, _ -> coming = true }); val s2 = GoogleSignIn(FakeGoogle.ID, FakeGoogle.SECRET, h, vault, { t }, { t += it; coming = false })
        assertEquals(Outcome.CANCELLED, s2.await(s2.start().also { coming = false }) { coming }); assertTrue(vault.kept.isEmpty()); assertFalse(s2.signedIn)
        // Pressed while it's being kept.
        var kept = false; val slow = object : CloudVault { override fun get(name: String) = vault.get(name); override fun put(name: String, value: String) = vault.put(name, value).also { kept = true }; override fun forget(name: String) = vault.forget(name) }
        val s3 = GoogleSignIn(FakeGoogle.ID, FakeGoogle.SECRET, http(), slow, { t }, { t += it })
        assertEquals(Outcome.CANCELLED, s3.await(s3.start()) { kept }); assertTrue(vault.kept.isEmpty())
    }

    @Test fun noCode() {
        g.say("code", FakeGoogle.Say(403, """{"error_code":"rate_limit_exceeded"}""")); fails<CloudError.SlowDown> { signIn().start() }
        g.say("code", FakeGoogle.HOTEL); fails<CloudError.Offline> { signIn().start() }
        g.say("code", FakeGoogle.Say(401, """{"error":"invalid_client"}""")); fails<CloudError.Blocked> { signIn().start() }
        g.say("code", FakeGoogle.Say(200, """{"device_code":"d","user_code":"A","verification_url":"http://elsewhere.example/device"}""")); fails<CloudError.Broken> { signIn().start() }
    }

    @Test fun theTokenIsRefreshed() {
        val s = signIn(); s.await(s.start()); g.asked.clear()
        t += 3_900_000; g.access = "access-2"
        assertEquals("access-2", s.token()); assertEquals("access-2", s.token()); assertEquals("asked once", 1, g.asked.size)
        assertEquals("refresh_token", g.asked.single().form["grant_type"])
    }

    @Test fun aRevokedSignIn() {
        vault.kept[GoogleSignIn.REFRESH] = "gone"; fails<CloudError.SignInEnded> { signIn().token() }
        vault.kept.clear(); fails<CloudError.SignInEnded> { signIn().token() }
        // Only Google's own "no" ends a sign-in: a fault or a hotel's page doesn't.
        vault.kept[GoogleSignIn.REFRESH] = g.refresh
        g.say("token", FakeGoogle.Say(500, "oops", "text/plain"), FakeGoogle.HOTEL, FakeGoogle.Say(400, "<html>bad gateway</html>", "text/html"))
        repeat(3) { fails<CloudError.Offline> { signIn().token() } }
        assertEquals(g.access, signIn().token())
    }

    @Test fun forgettingNeverTellsGoogle() {
        val s = signIn(); s.await(s.start()); val n = g.asked.size
        s.forget(); assertTrue(vault.kept.isEmpty()); assertEquals(n, g.asked.size)
        assertFalse(sources().any { "/revoke" in it.readText() })
    }

    // ---------------------------------------------------------------- Drive

    @Test fun saveListReadChangeDelete() {
        val d = drive(); val body = made(1)
        val id = d.newIds(1).single()
        val it = d.create(id, "tv.json.gz", body)
        assertEquals(GoogleDrive.md5(body), it.md5); assertEquals(FakeGoogle.NOW, it.created); assertEquals(body.size.toLong(), it.size)
        assertEquals(listOf(it), d.list()); assertArrayEquals(body, d.read(id, 9_999))
        val next = made(2); assertEquals(GoogleDrive.md5(next), d.update(id, next).md5); assertArrayEquals(next, d.read(id, 9_999))
        d.delete(id); d.delete(id); assertTrue(d.list().isEmpty())
        assertEquals("samandriley@example.com", d.account().email); assertEquals("0123456789", d.account().id)
        val list = g.asked.first { it.path == "/drive/v3/files" && it.method == "GET" && "mimeType" !in it.query["q"].orEmpty() }
        assertEquals("drive", list.query["spaces"]); assertEquals("'me' in owners and trashed = false", list.query["q"]); assertEquals("nextPageToken,files(id,mimeType,md5Checksum,size,modifiedTime,createdTime,trashed,ownedByMe,appProperties)", list.query["fields"])
        assertTrue("only the app's name", g.asked.all { it.headers["user-agent"] == "CatsEye/" + BuildConfig.VERSION_NAME })
        assertTrue("Google's time is passed on", times.isNotEmpty() && times.all { kotlin.math.abs(it - System.currentTimeMillis()) < 5_000 })
    }

    @Test fun aSecondTryMakesNoSecondFile() {
        val d = drive(); val id = d.newIds(1).single()
        d.create(id, "a", made(1)); assertEquals(1, g.files.size)
        d.create(id, "a", made(1)); assertEquals(1, g.files.size)
        d.create(id, "a", made(2)); assertEquals(1, g.files.size); assertArrayEquals("and it holds what was meant", made(2), g.files[id]!!.body)
    }

    @Test fun everyPage() {
        val d = drive(); g.pageSize = 2
        repeat(5) { d.create(d.newIds(1).single(), "f$it", byteArrayOf(1)) }
        assertEquals(5, d.list().size)
        g.say("list", FakeGoogle.Say(200, """{"files":[],"nextPageToken":"x"}"""), FakeGoogle.Say(200, """{"files":[],"nextPageToken":"x"}""")); fails<CloudError.Broken> { d.list() }
    }

    @Test fun aTokenRefusedEarlyIsReplacedOnce() {
        val d = drive(); d.list(); g.access = "access-2"
        g.asked.clear(); d.list(); assertEquals("refused, new token, again", listOf("/drive/v3/files", "/token", "/drive/v3/files"), g.asked.map { it.path })
        g.say("list", FakeGoogle.UNAUTHORIZED, FakeGoogle.UNAUTHORIZED); fails<CloudError.SignInEnded> { d.list() }
        g.refresh = "other"; g.access = "access-3"; fails<CloudError.SignInEnded> { d.list() }
    }

    @Test fun whatGoogleSaysNoWith() {
        val d = drive(); val id = d.newIds(1).single(); d.create(id, "a", byteArrayOf(1))
        g.say("update", FakeGoogle.FULL); fails<CloudError.Full> { d.update(id, byteArrayOf(2)) }
        for (r in listOf("rateLimitExceeded", "userRateLimitExceeded")) { g.say("update", FakeGoogle.error(403, r)); fails<CloudError.SlowDown> { d.update(id, byteArrayOf(2)) } }
        g.say("list", FakeGoogle.Say(429, FakeGoogle.error(429, "rateLimitExceeded").body, headers = mapOf("Retry-After" to "120"))); assertEquals(120_000L, fails<CloudError.SlowDown> { d.list() }.waitMs)
        g.say("list", FakeGoogle.Say(503, "", headers = mapOf("Retry-After" to "30"))); assertEquals(30_000L, fails<CloudError.Offline> { d.list() }.waitMs)
        g.say("list", FakeGoogle.error(403, "accessNotConfigured")); fails<CloudError.Blocked> { d.list() }
        fails<CloudError.Missing> { d.update("nowhere", byteArrayOf(1)) }; fails<CloudError.Missing> { d.read("nowhere", 9) }
        g.say("list", FakeGoogle.HOTEL); fails<CloudError.Offline> { d.list() }
        g.say("read", FakeGoogle.HOTEL); fails<CloudError.Offline> { d.read(id, 999) }
        g.say("list", FakeGoogle.Say(302, "", headers = mapOf("Location" to g.url + "/elsewhere"))); fails<CloudError.Offline> { d.list() }
        assertFalse("a redirect is never followed", g.asked.any { it.path == "/elsewhere" })
    }

    @Test fun halfAFileAndTooMuchFile() {
        val d = drive(); val id = d.newIds(1).single(); d.create(id, "a", ByteArray(5_000))
        g.say("read", FakeGoogle.Say(200, "x".repeat(4_000), "application/gzip", cutTo = 1_000)); fails<CloudError.Offline> { d.read(id, 9_999) }
        fails<CloudError.Broken> { d.read(id, 4_999) }; assertEquals(5_000, d.read(id, 5_000).size)
    }

    @Test fun anOldListOrDownloadShowsInTheFingerprint() {
        val d = drive(); val id = d.newIds(1).single(); val a = made(1); val b = made(2)
        d.create(id, "a", a); d.update(id, b)
        g.oldReads = 1; assertTrue(GoogleDrive.md5(d.read(id, 9_999)) != d.list().single().md5); assertEquals(d.list().single().md5, GoogleDrive.md5(d.read(id, 9_999)))
        g.oldLists = 1; assertEquals(GoogleDrive.md5(a), d.list().single().md5)
    }

    @Test fun anIdNeverChangesTheAddress() {
        fails<CloudError.Broken> { drive().read("../about", 9) }
        g.say("ids", FakeGoogle.Say(200, """{"ids":["a/b?c"]}""")); fails<CloudError.Broken> { drive().newIds(1) }
    }

    @Test fun nobodyThere() { val d = drive(); d.list(); g.close(); fails<CloudError.Offline> { d.list() } }

    // ---------------------------------------------------------------- the build and the rules

    @Test fun anOrdinaryBuildHasNoGoogle() { // Never compared as text: a failing assertEquals would put the real one in the report.
        assertTrue("this build carries an app ID", BuildConfig.GOOGLE_ID.isEmpty()); assertTrue("this build carries a secret", BuildConfig.GOOGLE_SECRET.isEmpty()); assertFalse(CloudBuild.on); assertFalse(BuildConfig.VERSION_NAME.endsWith("-house")) }

    private fun sources() = listOf("src/main/java", "app/src/main/java").map(::File).first { it.isDirectory }.walkTopDown().filter { it.extension == "kt" }.toList()

    @Test fun onlyGooglesTwoHostsOverHttps() {
        assertEquals("https://oauth2.googleapis.com", GoogleHttp.SIGN_IN); assertEquals("https://www.googleapis.com", GoogleHttp.DRIVE)
        val x = File(sources().first().path.substringBefore("java"), "res/xml/network_security_config.xml").readText().substringAfter("cleartextTrafficPermitted=\"false\"")
        for (h in listOf("oauth2.googleapis.com", "www.googleapis.com")) assertTrue(h, ">$h<" in x)
        // The test server can only be named by a test.
        assertTrue(sources().none { Regex("""\bpretend\s*=\s*[^n=]""").containsMatchIn(it.readText()) })
        // Something that isn't this machine must be https.
        fails<CloudError.Offline> { GoogleHttp("http://localhost:1", "http://localhost:1").signIn("x", "/", emptyList()) }
    }

    @Test fun nothingPrivateInTheLog() {
        val d = drive()
        for (e in listOf(FakeGoogle.FULL, FakeGoogle.error(403, "x"), FakeGoogle.error(429, "x"))) { g.say("list", e); try { d.list() } catch (x: CloudError) { ErrorLog.add("cloud", x.kind); assertNull(x.cause) } }
        val all = ErrorLog.report(emptyMap()); for (p in listOf(g.refresh, g.access, FakeGoogle.SECRET, "samandriley", "private words")) assertFalse(p, p in all)
        val src = sources().filter { "/cloud/" in it.path || it.name == "CloudUi.kt" }; assertTrue(src.size >= 6)
        for (f in src) f.readLines().filter { "ErrorLog.add" in it }.forEach { assertTrue("${f.name}: $it", Regex("""ErrorLog\.add\("cloud", (e\.kind|e\.javaClass\.simpleName|it|"[a-z ]+")\)""").containsMatchIn(it)) }
        for (l in File(src.first { it.name == "CloudSync.kt" }.path).readLines().filter { "host.log(" in it }) assertTrue(l, Regex("""host\.log\((e\.kind|e\.javaClass\.simpleName)\)""").containsMatchIn(l))
        assertTrue(src.none { Regex("""\b(println|Log\.[dweiv]|printStackTrace)\b""").containsMatchIn(it.readText()) })
    }
}
