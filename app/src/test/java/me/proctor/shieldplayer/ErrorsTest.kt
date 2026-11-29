package me.proctor.shieldplayer

import org.junit.Assert.assertEquals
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
        assertEquals(ErrorKind.STREAM_LIMIT, Errors.forPlayback(403, false, null))  // couldn't check: most likely cause
        assertEquals(ErrorKind.PLAYBACK, Errors.forPlayback(403, false, roomLeft))  // room left: not the limit
        assertEquals(ErrorKind.STREAM_LIMIT, Errors.forPlayback(401, false, AccountCheck(true, true, 1, 0))) // 1-stream plan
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
}
