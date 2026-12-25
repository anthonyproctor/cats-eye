package me.proctor.shieldplayer

import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.URLDecoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

/**
 * The rules for "Sign in with your phone", with no Android or socket code so they can be unit tested.
 * One session = one random 128-bit token, valid for [ttlMs], usable once.
 */
class PhoneLink(
    private val now: () -> Long = System::currentTimeMillis,
    val ttlMs: Long = 5 * 60_000L,
    random: SecureRandom = SecureRandom(),
    /**
     * 1.45 (Bring your favorites only; 0 for every login page): typing 30 channel names takes longer than [ttlMs], so a
     * device that opened the page inside [ttlMs] may keep using it this long after it first did. Nothing else can open
     * the page once [ttlMs] is over, so the code itself never lives longer than a sign-in code.
     */
    private val stayMs: Long = 0,
) {
    /** 22 url-safe characters = 128 random bits. Rides in the QR. */
    val token: String = ByteArray(16).also { random.nextBytes(it) }.let { Base64.getUrlEncoder().withoutPadding().encodeToString(it) }

    /**
     * 1.38 (D9, F21): a short code to type by hand, shown beside the QR as `/s/<6 chars>`. Drawn on its own from
     * [SHORT_ALPHABET] (32 symbols, 30 bits), never derived from [token], so knowing or guessing it says nothing
     * about the token. It shares this session's limits: one use (either form spends the session), [ttlMs], and
     * every wrong try of either form counts toward [MAX_WRONG].
     */
    val shortCode: String = CharArray(SHORT_LEN) { SHORT_ALPHABET[random.nextInt(SHORT_ALPHABET.length)] }.concatToString()
    private val createdAt = now()
    @Volatile var used = false
        private set
    private var wrongTokens = 0
    private val hits = HashMap<String, ArrayDeque<Long>>()

    /** Address to when it first opened the page (only with [stayMs]). */
    private val guests = HashMap<String, Long>()
    /** True once a device has opened the page (only with [stayMs]). */
    val opened: Boolean @Synchronized get() = guests.isNotEmpty()

    /** Over for every device: past [ttlMs], and past [stayMs] for each that opened the page in time. */
    val expired: Boolean @Synchronized get() = now().let { t -> t - createdAt >= ttlMs && guests.values.none { t - it < stayMs } }
    private fun expiredFor(ip: String): Boolean { val t = now(); return t - createdAt >= ttlMs && guests[ip]?.let { t - it < stayMs } != true }
    val remainingMs get() = (ttlMs - (now() - createdAt)).coerceAtLeast(0)

    /** Constant-time compare, so response timing says nothing about how close a guess was. */
    fun tokenMatches(candidate: String?): Boolean {
        if (candidate == null) return false
        return MessageDigest.isEqual(candidate.toByteArray(Charsets.UTF_8), token.toByteArray(Charsets.UTF_8))
    }

    enum class Verdict { OK, NOT_FOUND, FORBIDDEN, TOO_MANY, GONE }

    /**
     * Constant-time compare of a typed short code. Case and Crockford look-alikes (O for 0, I and L for 1) are
     * forgiven because people type it by hand; that folds symbols that never appear, so it widens nothing.
     */
    fun shortCodeMatches(candidate: String?): Boolean {
        if (candidate == null || candidate.length != SHORT_LEN) return false
        return MessageDigest.isEqual(normalizeShort(candidate).toByteArray(Charsets.UTF_8), shortCode.toByteArray(Charsets.UTF_8))
    }

    /** Checks one request. [path] is the request path, "/s/<token>" or "/s/<short code>". */
    @Synchronized
    fun check(source: InetAddress, path: String): Verdict {
        if (!isPrivate(source)) return Verdict.FORBIDDEN
        if (path == "/favicon.ico") return Verdict.NOT_FOUND // browsers ask for this; it isn't a guess
        val ip = source.hostAddress ?: "?"
        if (!allow(ip)) return Verdict.TOO_MANY
        if (expiredFor(ip) || used || wrongTokens >= MAX_WRONG) return Verdict.GONE
        val candidate = path.removePrefix("/s/").takeIf { path.startsWith("/s/") }?.substringBefore('?')?.trimEnd('/')
        if (!tokenMatches(candidate) && !shortCodeMatches(candidate)) { wrongTokens++; return Verdict.NOT_FOUND }
        if (stayMs > 0 && guests.size < MAX_GUESTS) guests.putIfAbsent(ip, now())
        return Verdict.OK
    }

    /** Marks the token spent. Returns false if it was already used or expired (only the first caller wins). */
    @Synchronized
    fun consume(): Boolean {
        if (used || expired) return false
        used = true
        return true
    }

    /** At most [MAX_PER_MINUTE] requests a minute from one address. */
    private fun allow(ip: String): Boolean {
        val t = now()
        val q = hits.getOrPut(ip) { ArrayDeque() }
        while (q.isNotEmpty() && t - q.first() > 60_000) q.removeFirst()
        if (q.size >= MAX_PER_MINUTE) return false
        q.addLast(t)
        return true
    }

    data class Form(val server: String, val username: String, val password: String)

    companion object {
        const val MAX_PER_MINUTE = 20
        const val MAX_WRONG = 10 // after this many wrong tokens the session closes for good
        const val MAX_BODY = 4096
        /** 1.45: the favorites page's list and answers (200 names, and 300 titles since 1.46); sign-in keeps [MAX_BODY]. */
        const val MAX_LIST_BODY = 64 * 1024
        const val STAY_MS = 30 * 60_000L
        private const val MAX_GUESTS = 8
        private const val MAX_LIST_FIELDS = 900
        private val LIST_KEY = Regex("(names|titles|act|v|[ckf]\\d{1,4})")
        const val SHORT_LEN = 6
        /** Crockford base 32: digits and capitals without I, L, O and U. */
        const val SHORT_ALPHABET = "0123456789ABCDEFGHJKMNPQRSTVWXYZ"

        fun normalizeShort(s: String): String = s.uppercase(java.util.Locale.ROOT).map { when (it) { 'O' -> '0'; 'I', 'L' -> '1'; else -> it } }.joinToString("")

        /** Home-network addresses only: RFC 1918, link-local, unique-local IPv6 and loopback. */
        fun isPrivate(a: InetAddress): Boolean = when (a) {
            is Inet4Address -> a.isSiteLocalAddress || a.isLinkLocalAddress || a.isLoopbackAddress
            is Inet6Address -> {
                val b0 = a.address[0].toInt() and 0xFF
                a.isLinkLocalAddress || a.isLoopbackAddress || (b0 and 0xFE) == 0xFC ||
                    (a.isIPv4CompatibleAddress && InetAddress.getByAddress(a.address.copyOfRange(12, 16)).let { isPrivate(it) })
            }
            else -> false
        }

        /** Parses an application/x-www-form-urlencoded body. Missing fields are empty; unknown fields are ignored. */
        fun parseForm(body: String): Form? {
            if (body.length > MAX_BODY) return null
            val map = HashMap<String, String>()
            for (pair in body.split('&')) {
                if (pair.isEmpty()) continue
                val k = pair.substringBefore('=')
                val v = pair.substringAfter('=', "")
                val key = runCatching { URLDecoder.decode(k, "UTF-8") }.getOrNull() ?: return null
                val value = runCatching { URLDecoder.decode(v, "UTF-8") }.getOrNull() ?: return null
                if (key in setOf("server", "username", "password") && key !in map) map[key] = value
            }
            val f = Form(map["server"].orEmpty().trim(), map["username"].orEmpty().trim(), map["password"].orEmpty())
            if (f.server.isEmpty() || f.server.length > 300 || f.username.length > 200 || f.password.length > 200) return null
            return f
        }

        /** Parses a form with only [allowed] fields. Null when none of them has a value or the body is too big. */
        fun parseFields(body: String, allowed: Set<String>): Map<String, String>? {
            if (body.length > MAX_BODY) return null
            val map = LinkedHashMap<String, String>()
            for (pair in body.split('&')) {
                if (pair.isEmpty()) continue
                val key = runCatching { URLDecoder.decode(pair.substringBefore('='), "UTF-8") }.getOrNull() ?: return null
                val value = runCatching { URLDecoder.decode(pair.substringAfter('=', ""), "UTF-8") }.getOrNull() ?: return null
                if (key in allowed && key !in map && value.length <= 300) map[key] = if (key.contains("password")) value else value.trim()
            }
            return map.filterValues { it.isNotEmpty() }.takeIf { it.isNotEmpty() }
        }

        /** 1.45: the favorites page's fields, only the ones it has: names, titles (1.46), act, v, and c, k or f with a row number. Null when it isn't a form. */
        fun parseList(body: String): Map<String, String>? {
            if (body.length > MAX_LIST_BODY) return null
            val map = HashMap<String, String>()
            for (pair in body.split('&')) {
                if (pair.isEmpty()) continue
                if (map.size >= MAX_LIST_FIELDS) return null
                val key = pair.substringBefore('=')
                if (!LIST_KEY.matches(key) || key in map) continue
                val v = runCatching { URLDecoder.decode(pair.substringAfter('=', ""), "UTF-8") }.getOrNull() ?: return null
                map[key] = when (key) { "names" -> v.take(BringNames.MAX_TEXT + 1); "titles" -> v.take(BringTitles.MAX_TEXT + 1); else -> v.take(BringTitles.MAX_LEN + 20) }
            }
            return map
        }

        fun escapeHtml(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;").replace("'", "&#39;")
    }
}
