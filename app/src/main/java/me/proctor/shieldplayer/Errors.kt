package me.proctor.shieldplayer

import java.io.IOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException

/** What went wrong, as the viewer needs to understand it. */
enum class ErrorKind { BAD_LOGIN, ACCOUNT_INACTIVE, STREAM_LIMIT, UNREACHABLE, NOT_XTREAM, BAD_ADDRESS, SERVER, NOT_AVAILABLE, PLAYBACK, UNKNOWN }

/** A message for the TV: a short title, one plain sentence, and what the retry button says. */
data class Friendly(val kind: ErrorKind, val title: String, val body: String, val retry: String = "Try again")

/** What a fresh player_api check says about the account, used to explain a playback refusal. */
data class AccountCheck(val authOk: Boolean, val active: Boolean, val maxConnections: Int, val activeConnections: Int,
                        /** 1.50: the service said how many streams are on. False: [activeConnections] is only a guess (0). */ val counted: Boolean = true)

/**
 * Maps real Xtream and HTTP signals to messages. Pure Kotlin so every mapping is unit tested.
 * Nothing here ever contains a URL, username or password.
 */
object Errors {
    fun friendly(kind: ErrorKind, status: String? = null): Friendly = when (kind) {
        ErrorKind.BAD_LOGIN -> Friendly(kind, "Wrong username or password",
            "Check the sign-in details from your provider and try again.", "Edit sign-in")
        ErrorKind.ACCOUNT_INACTIVE -> Friendly(kind, "Your account isn’t active",
            "Your provider says it’s ${status?.lowercase() ?: "not active"}. Renew it or contact them, then try again.")
        ErrorKind.STREAM_LIMIT -> Friendly(kind, "This account may be in use on another device",
            "Your plan allows a limited number of streams at once. Stop watching on the other device, then try again.")
        ErrorKind.UNREACHABLE -> Friendly(kind, "Can’t reach your TV service",
            "Check this TV’s internet connection. The service may also be down for a moment.")
        ErrorKind.NOT_XTREAM -> Friendly(kind, "That address doesn’t look right",
            "The server answered, but not like an Xtream Codes service. Check the address.", "Edit sign-in")
        ErrorKind.BAD_ADDRESS -> Friendly(kind, "That server address isn’t valid",
            "It should look like http://host:8080.", "Edit sign-in")
        ErrorKind.SERVER -> Friendly(kind, "The service had a problem", "It answered with an error. Try again in a minute.")
        ErrorKind.NOT_AVAILABLE -> Friendly(kind, "This title isn’t available", "Your provider couldn’t find it. Try another.")
        ErrorKind.PLAYBACK -> Friendly(kind, "This isn’t playing right now", "Try another, or try again in a minute.")
        ErrorKind.UNKNOWN -> Friendly(kind, "Something went wrong", "Try again in a minute.")
    }

    /** HTTP status from a player_api call. */
    fun fromApiHttp(code: Int): ErrorKind = when (code) {
        401, 403 -> ErrorKind.BAD_LOGIN
        404 -> ErrorKind.NOT_XTREAM
        in 500..599 -> ErrorKind.SERVER
        in 200..299 -> ErrorKind.UNKNOWN
        else -> ErrorKind.SERVER
    }

    /** A thrown network exception (no connection, DNS, timeout, TLS). */
    fun fromThrowable(e: Throwable): ErrorKind = when (e) {
        is XtreamException -> e.kind
        is UnknownHostException, is ConnectException, is NoRouteToHostException, is SocketTimeoutException, is SSLException -> ErrorKind.UNREACHABLE
        is SocketException, is IOException -> ErrorKind.UNREACHABLE
        else -> ErrorKind.UNKNOWN
    }

    /** The user_info block from player_api. */
    fun fromAuth(authOk: Boolean, status: String?): ErrorKind? = when {
        !authOk -> ErrorKind.BAD_LOGIN
        status != null && !status.equals("Active", ignoreCase = true) -> ErrorKind.ACCOUNT_INACTIVE
        else -> null
    }

    /**
     * A stream that wouldn't play. [httpStatus] is the response code if the player got one, [network] is true
     * for connection failures and timeouts, and [check] is a fresh account check (null if it couldn't be made).
     * Xtream panels refuse an extra stream with 4xx codes (403 is the usual one; 401, 429, 458 and 509 are seen
     * too), so a 4xx on an active account at or over its connection limit reads as "in use on another device".
     * 1.34.2: only then. A 4xx with room left on the account is the provider refusing this title (NOT_AVAILABLE),
     * and a check that failed proves nothing, so it gets the neutral PLAYBACK message, never STREAM_LIMIT.
     */
    fun forPlayback(httpStatus: Int?, network: Boolean, check: AccountCheck?): ErrorKind {
        if (network) return ErrorKind.UNREACHABLE
        val code = httpStatus ?: return ErrorKind.PLAYBACK
        if (check != null) {
            fromAuth(check.authOk, if (check.active) "Active" else "Disabled")?.let { return it }
        }
        return when {
            code == 404 || code == 410 -> ErrorKind.NOT_AVAILABLE
            code == 416 -> ErrorKind.PLAYBACK // 1.49.1: about this part of the file, never the title or another device
            code in 400..499 -> when {
                check == null -> ErrorKind.PLAYBACK
                check.maxConnections > 0 && check.activeConnections >= check.maxConnections -> ErrorKind.STREAM_LIMIT
                else -> ErrorKind.NOT_AVAILABLE
            }
            code in 500..599 -> ErrorKind.SERVER
            else -> ErrorKind.PLAYBACK
        }
    }

    /**
     * 1.34.2: the problem-log line for a refused stream: the player's error name, the HTTP status and what the account
     * check said. Nothing else, so it never carries a URL, username, password or token. 1.49.1: [range], the byte asked
     * for and the file's length ([RangeRefused.words]).
     */
    fun playbackLog(errorCodeName: String, httpStatus: Int?, checkTried: Boolean, check: AccountCheck?, range: String? = null): String {
        val http = httpStatus?.let { "HTTP $it" } ?: "no HTTP status"
        val account = when {
            !checkTried -> "no account check"
            check == null -> "account check failed"
            !check.authOk -> "account login refused"
            else -> "account ${if (check.active) "Active" else "Disabled"}, ${check.activeConnections} of ${check.maxConnections} streams in use"
        }
        return "Playback refused: $errorCodeName, $http, $account" + range?.let { ", $it" }.orEmpty()
    }
}

/**
 * 1.18 (review C1): [runCatching] for code that suspends. It catches failures like [runCatching] but rethrows a
 * coroutine's cancellation, so a cancelled job stops instead of carrying on with a fallback.
 */
inline fun <R> catchingNotCancel(block: () -> R): Result<R> = try {
    Result.success(block())
} catch (c: kotlin.coroutines.cancellation.CancellationException) {
    throw c
} catch (t: Throwable) {
    Result.failure(t)
}
