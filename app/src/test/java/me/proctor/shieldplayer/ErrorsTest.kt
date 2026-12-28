package me.proctor.shieldplayer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLHandshakeException

class ErrorsTest {
    @Test fun authReplyMapsToBadLoginAndInactive() {
        try { Xtream.checkAuth("""{"user_info":{"auth":0}}"""); throw AssertionError() } catch (e: XtreamException) { assertEquals(ErrorKind.BAD_LOGIN, e.kind) }
        for (st in listOf("Expired", "Disabled", "Banned")) {
            try { Xtream.checkAuth("""{"user_info":{"auth":1,"status":"$st"}}"""); throw AssertionError() } catch (e: XtreamException) { assertEquals(ErrorKind.ACCOUNT_INACTIVE, e.kind) }
        }
        try { Xtream.checkAuth("<html>"); throw AssertionError() } catch (e: XtreamException) { assertEquals(ErrorKind.NOT_XTREAM, e.kind) }
        assertEquals(ErrorKind.BAD_LOGIN, Errors.fromAuth(false, "Active"))
        assertEquals(ErrorKind.ACCOUNT_INACTIVE, Errors.fromAuth(true, "Expired"))
        assertEquals(null, Errors.fromAuth(true, "Active"))
        assertEquals(null, Errors.fromAuth(true, null))
    }

    @Test fun activeConnectionsParsed() {
        val a = Xtream.checkAuth("""{"user_info":{"auth":1,"status":"Active","max_connections":"1","active_cons":"1"}}""")
        assertEquals(1, a.maxConnections)
        assertEquals(1, a.activeConnections)
    }

    @Test fun apiHttpCodes() {
        assertEquals(ErrorKind.BAD_LOGIN, Errors.fromApiHttp(401))
        assertEquals(ErrorKind.BAD_LOGIN, Errors.fromApiHttp(403))
        assertEquals(ErrorKind.NOT_XTREAM, Errors.fromApiHttp(404))
        assertEquals(ErrorKind.SERVER, Errors.fromApiHttp(502))
    }

    @Test fun networkFailuresAreUnreachable() {
        for (e in listOf(UnknownHostException(), ConnectException(), SocketTimeoutException(), SSLHandshakeException("x"), java.io.IOException()))
            assertEquals(ErrorKind.UNREACHABLE, Errors.fromThrowable(e))
        assertEquals(ErrorKind.BAD_LOGIN, Errors.fromThrowable(XtreamException("m", kind = ErrorKind.BAD_LOGIN)))
        assertEquals(ErrorKind.UNKNOWN, Errors.fromThrowable(IllegalStateException()))
    }

    @Test fun playbackRefusals() {
        val oneUsed = AccountCheck(true, true, 1, 1)
        val roomLeft = AccountCheck(true, true, 2, 1)
        assertEquals(ErrorKind.STREAM_LIMIT, Errors.forPlayback(403, false, oneUsed))
        assertEquals(ErrorKind.STREAM_LIMIT, Errors.forPlayback(458, false, oneUsed))
        assertEquals(ErrorKind.STREAM_LIMIT, Errors.forPlayback(403, false, AccountCheck(true, true, 2, 3))) // over
        assertEquals(ErrorKind.BAD_LOGIN, Errors.forPlayback(403, false, AccountCheck(false, true, 1, 0)))
        assertEquals(ErrorKind.ACCOUNT_INACTIVE, Errors.forPlayback(403, false, AccountCheck(true, false, 1, 0)))
        assertEquals(ErrorKind.NOT_AVAILABLE, Errors.forPlayback(404, false, roomLeft))
        assertEquals(ErrorKind.SERVER, Errors.forPlayback(503, false, oneUsed))
        assertEquals(ErrorKind.UNREACHABLE, Errors.forPlayback(null, true, null))
        assertEquals(ErrorKind.PLAYBACK, Errors.forPlayback(null, false, oneUsed))
    }

    @Test fun everyKindHasAFriendlyMessageWithoutSecrets() {
        for (k in ErrorKind.entries) {
            val f = Errors.friendly(k, "Expired")
            assertTrue(f.title.isNotBlank())
            assertTrue(f.body.isNotBlank())
            assertTrue(f.retry.isNotBlank())
            assertFalse(f.body.contains("http://") && k != ErrorKind.BAD_ADDRESS)
        }
        assertTrue(Errors.friendly(ErrorKind.STREAM_LIMIT).title.contains("another device"))
        assertTrue(Errors.friendly(ErrorKind.ACCOUNT_INACTIVE, "Expired").body.contains("expired"))
    }

    // 1.34.2: one title refused (Crime in Progress) while other shows play. The account is not at its limit, so the
    // provider is refusing that title, not counting another device.
    @Test fun oneTitle4xxWithAccountNotAtLimitIsNotAvailable() {
        val roomLeft = AccountCheck(true, true, 2, 1)
        assertEquals(ErrorKind.NOT_AVAILABLE, Errors.forPlayback(403, false, roomLeft))
        assertEquals(ErrorKind.NOT_AVAILABLE, Errors.forPlayback(401, false, AccountCheck(true, true, 1, 0))) // 1-stream plan, idle
        assertEquals(ErrorKind.NOT_AVAILABLE, Errors.forPlayback(458, false, AccountCheck(true, true, 0, 0))) // no limit reported
        assertFalse(Errors.friendly(Errors.forPlayback(403, false, roomLeft)).title.contains("another device"))
    }

    // 1.34.2: a failed account check proves nothing, so it never says "in use on another device".
    @Test fun failedAccountCheckNeverBlamesAnotherDevice() {
        for (code in listOf(401, 403, 405, 429, 451, 458)) {
            val k = Errors.forPlayback(code, false, null)
            assertNotEquals(ErrorKind.STREAM_LIMIT, k)
            assertEquals(ErrorKind.PLAYBACK, k)
            assertFalse(Errors.friendly(k).title.contains("another device"))
        }
    }

    // 1.34.2: the problem-log line names the player error, the HTTP status and the account check, and nothing else.
    @Test fun playbackLogLineHasStatusAndCheckButNoSecrets() {
        val line = Errors.playbackLog("ERROR_CODE_IO_BAD_HTTP_STATUS", 403, true, AccountCheck(true, true, 2, 1))
        assertEquals("Playback refused: ERROR_CODE_IO_BAD_HTTP_STATUS, HTTP 403, account Active, 1 of 2 streams in use", line)
        assertEquals("Playback refused: ERROR_CODE_IO_BAD_HTTP_STATUS, HTTP 403, account check failed",
            Errors.playbackLog("ERROR_CODE_IO_BAD_HTTP_STATUS", 403, true, null))
        assertEquals("Playback refused: ERROR_CODE_DECODING_FAILED, no HTTP status, no account check",
            Errors.playbackLog("ERROR_CODE_DECODING_FAILED", null, false, null))
        assertEquals("Playback refused: ERROR_CODE_IO_BAD_HTTP_STATUS, HTTP 403, account Disabled, 0 of 1 streams in use",
            Errors.playbackLog("ERROR_CODE_IO_BAD_HTTP_STATUS", 403, true, AccountCheck(true, false, 1, 0)))
        assertEquals("Playback refused: ERROR_CODE_IO_BAD_HTTP_STATUS, HTTP 401, account login refused",
            Errors.playbackLog("ERROR_CODE_IO_BAD_HTTP_STATUS", 401, true, AccountCheck(false, true, 1, 0)))
        for (l in listOf(line)) { assertFalse(l.contains("http://")); assertFalse(l.contains("username")); assertFalse(l.contains("password")) }
    }

    // 1.49.1: a 416 is about this part of the file: never the title, never another device, even with the account at its limit.
    @Test fun aRefusedRangeBlamesNeitherTheTitleNorAnotherDevice() {
        assertEquals(ErrorKind.PLAYBACK, Errors.forPlayback(416, false, AccountCheck(true, true, 1, 0)))
        assertEquals(ErrorKind.PLAYBACK, Errors.forPlayback(416, false, AccountCheck(true, true, 1, 1)))
        assertEquals("a real account problem still says so", ErrorKind.ACCOUNT_INACTIVE, Errors.forPlayback(416, false, AccountCheck(true, false, 1, 0)))
        assertEquals(ErrorKind.BAD_LOGIN, Errors.forPlayback(416, false, AccountCheck(false, true, 1, 0)))
    }
}
