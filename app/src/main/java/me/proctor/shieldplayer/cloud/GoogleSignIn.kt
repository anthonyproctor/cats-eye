package me.proctor.shieldplayer.cloud

import me.proctor.shieldplayer.sync.Json
import me.proctor.shieldplayer.sync.LocalVault

/** Where the sign-in is kept. On the TV that's the app's vault, locked with the TV's own key store. */
interface CloudVault {
    fun get(name: String): String?
    /** True only when it's safely kept. */
    fun put(name: String, value: String): Boolean
    fun forget(name: String)
}

class TvVault(private val v: LocalVault) : CloudVault {
    override fun get(name: String) = v.get(name)
    override fun put(name: String, value: String) = v.putNow(name, value)
    override fun forget(name: String) = v.put(name, null)
}

/**
 * Signing in with a code typed on a phone, and keeping the sign-in fresh. The lasting token goes in [vault] only; the
 * short one stays in memory. Nothing here tells Google to cancel a sign-in: that would sign out every TV.
 */
class GoogleSignIn(
    private val id: String,
    private val secret: String,
    private val http: GoogleHttp,
    private val vault: CloudVault,
    private val elapsed: () -> Long,
    private val sleep: (Long) -> Unit = { Thread.sleep(it) },
) {
    /** [userCode] and [address] are shown exactly as Google sent them. */
    class Code(val userCode: String, val address: String, internal val deviceCode: String, internal val until: Long, internal var waitMs: Long)

    enum class Outcome { DONE, PRESSED_NO, RAN_OUT, WORK_ACCOUNT, WRONG_ACCOUNT, NOT_AVAILABLE, NO_FOLDER, NOT_KEPT, CANCELLED }

    private var access: String? = null
    private var accessUntil = 0L
    /** The sign-in [access] came from. Somebody may have signed in again since, with another account. */
    private var accessOf: String? = null

    val signedIn: Boolean get() = vault.get(REFRESH) != null

    /** Asks for a code. */
    fun start(): Code {
        val a = http.signIn("code", "/device/code", listOf("client_id" to id, "scope" to SCOPE))
        val m = a.json
        if (!a.ok) throw refusal(a)
        val user = Json.s(m, "user_code"); val at = Json.s(m, "verification_url") ?: Json.s(m, "verification_uri"); val dev = Json.s(m, "device_code")
        if (m == null) throw CloudError.Offline()
        if (user.isNullOrBlank() || user.length > 40 || dev.isNullOrBlank() || at == null || !at.startsWith("https://") || at.length > 200) throw CloudError.Broken()
        val life = (Json.l(m, "expires_in") ?: 1800).coerceIn(30, 24 * 3600)
        val every = (Json.l(m, "interval") ?: 5).coerceIn(1, 300)
        return Code(user, at, dev, elapsed() + life * 1000, every * 1000)
    }

    /**
     * Waits for the phone. Blocks until there's an answer, the code runs out or [stopped] says so. An interrupt alone isn't
     * enough: Android's own HTTP code swallows it, and what's left looks like the Wi-Fi blinking. Once stopped, nothing is
     * kept, even when Google's yes is already on its way.
     */
    fun await(c: Code, stopped: () -> Boolean = { false }): Outcome {
        while (true) {
            if (stopped()) return Outcome.CANCELLED
            if (elapsed() + c.waitMs > c.until) return Outcome.RAN_OUT
            sleep(c.waitMs)
            if (stopped()) return Outcome.CANCELLED
            ask(c, stopped)?.let { return it }
        }
    }

    /** One question; null means keep waiting. */
    private fun ask(c: Code, stopped: () -> Boolean): Outcome? {
        val a = try {
            http.signIn("wait", "/token", listOf("client_id" to id, "client_secret" to secret, "device_code" to c.deviceCode, "grant_type" to "urn:ietf:params:oauth:grant-type:device_code"))
        } catch (e: CloudError.Offline) { c.waitMs = minOf(c.waitMs * 2, 60_000); return null } // the Wi-Fi blinked: the code is still good
        val m = a.json
        if (a.ok) {
            val refresh = Json.s(m, "refresh_token"); val token = Json.s(m, "access_token")
            if (m == null) return null
            // Only a full yes counts: the folder's permission can be left unticked on the phone.
            if (SCOPE !in Json.s(m, "scope").orEmpty().split(' ')) return Outcome.NO_FOLDER
            if (refresh == null || token == null) throw CloudError.Broken()
            if (stopped()) return Outcome.CANCELLED
            if (!vault.put(REFRESH, refresh)) return Outcome.NOT_KEPT
            if (stopped()) { forget(); return Outcome.CANCELLED } // pressed while it was being kept
            keep(token, m, refresh)
            return Outcome.DONE
        }
        return when (error(m)) {
            "authorization_pending" -> null
            "slow_down" -> { c.waitMs += 5_000; null }
            "access_denied" -> Outcome.PRESSED_NO
            "invalid_grant", "expired_token" -> Outcome.RAN_OUT
            "admin_policy_enforced" -> Outcome.WORK_ACCOUNT
            "org_internal", "client_user_mismatch" -> Outcome.WRONG_ACCOUNT
            "invalid_client", "unauthorized_client", "unsupported_grant_type" -> Outcome.NOT_AVAILABLE
            else -> when (val e = refusal(a)) {
                is CloudError.Offline -> { c.waitMs = minOf(maxOf(c.waitMs * 2, e.waitMs), 60_000); null }
                is CloudError.SlowDown -> { c.waitMs = minOf(maxOf(c.waitMs * 2, e.waitMs), 60_000); null }
                else -> throw e
            }
        }
    }

    /** A token that's good now, asking Google for a new one when the last has run out. */
    @Synchronized fun token(): String {
        val kept = vault.get(REFRESH)
        access?.let { if (elapsed() < accessUntil && (kept == null || kept == accessOf)) return it }
        val refresh = kept ?: throw CloudError.SignInEnded()
        val a = http.signIn("refresh", "/token", listOf("client_id" to id, "client_secret" to secret, "refresh_token" to refresh, "grant_type" to "refresh_token"))
        if (!a.ok) throw if (error(a.json) == "invalid_grant") CloudError.SignInEnded() else refusal(a)
        val m = a.json ?: throw CloudError.Offline()
        val token = Json.s(m, "access_token") ?: throw CloudError.Broken()
        Json.s(m, "scope")?.let { if (SCOPE !in it.split(' ')) throw CloudError.SignInEnded() }
        val next = Json.s(m, "refresh_token")
        if (next != null && next != refresh) vault.put(REFRESH, next)
        keep(token, m, if (next != null && vault.get(REFRESH) == next) next else refresh)
        return token
    }

    private fun keep(token: String, m: Map<*, *>, of: String) {
        access = token; accessOf = of
        accessUntil = elapsed() + ((Json.l(m, "expires_in") ?: 3600) - 60).coerceAtLeast(0) * 1000
    }

    /** [token] was refused: the next [token] call asks for a new one (unless somebody already did). */
    @Synchronized fun refused(token: String) { if (access == token) access = null }

    /** This TV forgets the sign-in. Google isn't told, so the other TVs stay signed in. */
    @Synchronized fun forget() { access = null; vault.forget(REFRESH); vault.forget(ACCOUNT) }

    private fun error(m: Map<*, *>?): String? = (m?.get("error") as? String) ?: Json.s(m, "error_code")

    private fun refusal(a: GoogleAnswer): CloudError = when {
        a.status >= 500 || a.status in 300..399 || a.json == null -> CloudError.Offline(a.retryAfterMs)
        a.status == 429 || error(a.json) in setOf("rate_limit_exceeded", "slow_down") -> CloudError.SlowDown(a.retryAfterMs)
        else -> CloudError.Blocked()
    }

    companion object {
        /** Only the files this app makes. Google's guide also lists drive.appdata (a hidden folder) for TVs, but its server says "Invalid device flow scope" to it (12/29/2026). */
        const val SCOPE = "https://www.googleapis.com/auth/drive.file"
        const val REFRESH = "google_refresh"
        const val ACCOUNT = "google_account"
    }
}
