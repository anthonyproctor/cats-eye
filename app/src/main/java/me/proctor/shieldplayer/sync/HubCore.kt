package me.proctor.shieldplayer.sync

import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.URI
import java.security.SecureRandom

/** Who may talk to a hub: home network (RFC 1918, link-local, ULA, loopback) and Tailscale (100.64.0.0/10, fd7a:115c:a1e0::/48). */
object HubNet {
    fun allowed(a: InetAddress): Boolean = when (a) {
        is Inet4Address -> {
            val b = a.address.map { it.toInt() and 0xFF }
            a.isSiteLocalAddress || a.isLinkLocalAddress || a.isLoopbackAddress || (b[0] == 100 && b[1] in 64..127)
        }
        is Inet6Address -> {
            val b = a.address.map { it.toInt() and 0xFF }
            a.isLinkLocalAddress || a.isLoopbackAddress || (b[0] and 0xFE) == 0xFC ||
                (b[0] == 0xfd && b[1] == 0x7a && b[2] == 0x11 && b[3] == 0x5c && b[4] == 0xa1 && b[5] == 0xe0) ||
                (a.isIPv4CompatibleAddress && allowed(InetAddress.getByAddress(a.address.copyOfRange(12, 16))))
        }
        else -> false
    }

    fun tailscale(a: InetAddress): Boolean { val b = a.address.map { it.toInt() and 0xFF }; return (a is Inet4Address && b[0] == 100 && b[1] in 64..127) || (a is Inet6Address && b[0] == 0xfd && b[1] == 0x7a && b[2] == 0x11 && b[3] == 0x5c) }

    /** Loopback, or the same subnet as [lan] (its interface's prefix; /24 if unknown). */
    fun sameSubnet(a: InetAddress, lan: InetAddress?): Boolean {
        if (a.isLoopbackAddress) return true
        lan ?: return false
        val prefix = runCatching { java.net.NetworkInterface.getByInetAddress(lan)?.interfaceAddresses?.firstOrNull { it.address == lan }?.networkPrefixLength?.toInt() }.getOrNull() ?: 24
        return inPrefix(a, lan, prefix)
    }

    fun inPrefix(a: InetAddress, net: InetAddress, prefix: Int): Boolean {
        val x = a.address; val y = net.address
        if (x.size != y.size) return false
        var bits = prefix.coerceIn(0, x.size * 8); var i = 0
        while (bits >= 8) { if (x[i] != y[i]) return false; bits -= 8; i++ }
        if (bits == 0) return true
        val mask = (0xFF shl (8 - bits)) and 0xFF
        return (x[i].toInt() and mask) == (y[i].toInt() and mask)
    }

    /** A literal IP (no DNS lookup) that's allowed. Host names are refused. */
    fun allowedHost(host: String?): Boolean {
        val h = host?.trim()?.removePrefix("[")?.removeSuffix("]")?.takeIf { it.isNotEmpty() } ?: return false
        if (!h.matches(Regex("[0-9a-fA-F:.]+")) || !(h.contains('.') || h.contains(':'))) return false
        return runCatching { allowed(InetAddress.getByName(h)) }.getOrDefault(false)
    }

    /** "moved", repoints and hub addresses only ever go to an http:// address on the home network or Tailscale. */
    fun privateUrl(url: String?): Boolean = runCatching {
        val u = URI(url ?: return false)
        u.scheme == "http" && u.userInfo == null && allowedHost(u.host) && (u.path.isNullOrEmpty() || u.path == "/") && u.query == null
    }.getOrDefault(false)

    /** DNS-rebinding guard for every server on the TV and hub: IP literals, localhost, catseye*.local, [ownName].local. */
    fun hostOk(hostHeader: String?, ownName: String? = null): Boolean {
        var h = hostHeader?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: return false
        h = if (h.startsWith("[")) h.substring(1, h.indexOf(']').takeIf { it > 0 } ?: h.length) else if (h.count { it == ':' } == 1) h.substringBefore(':') else h
        if (h.matches(Regex("[0-9a-f:.]+")) && (h.contains('.') || h.contains(':'))) return true
        return h == "localhost" || (h.startsWith("catseye") && h.endsWith(".local")) || (ownName != null && h == ownName.lowercase() + ".local")
    }
}

data class HubResponse(val status: Int, val json: String, val sig: String? = null)

/**
 * The hub, independent of where it runs (inside the app, or mirrored by hub/catseye_hub.py). Protocol v2:
 * docs/hub-protocol.md. State is saved through [persist]; the secrets key comes from [secretKey] and is stored
 * apart from the state. Device keys and codes are encrypted with it. Nothing here logs.
 */
class HubCore(
    val hubId: String,
    var name: String,
    private val secretKey: ByteArray,
    private val clock: () -> Long = System::currentTimeMillis,
    private val random: SecureRandom = SecureRandom(),
    /** Told when state changed; calls the function it's given (off the request path, debounced) to get the state JSON. */
    private val persist: (() -> String) -> Unit = {},
) {
    data class Device(val id: String, val name: String, val keyEnc: String, val role: String, var lastSeen: Long, var cursor: Long = 0)
    data class Lease(val id: String, val loginId: String, val deviceId: String, val deviceName: String, var expires: Long, val purpose: String, val askId: String? = null)
    private data class Pending(val deviceName: String, val deviceId: String?, val a: String, val at: Long)
    /** The hub's half of a v3 run, kept until the device's confirm arrives. */
    private class Run(val t: ByteArray, val keys: PairingV3.Keys, val at: Long, val purpose: String, val name: String?, val wantId: String?, val answer: String, val codeRef: String? = null, val src: String? = null)
    private class Ident(val sign: java.security.PrivateKey, val box: java.security.PrivateKey, val signPub: String, val boxPub: String)
    private data class Invite(val deviceName: String, val expires: Long, var used: Boolean = false)
    private class Ctx(val dev: Device, val key: ByteArray, val nonce: String)

    private val records = LinkedHashMap<String, Pair<Record, Long>>()
    private var seq = 0L
    private val devices = LinkedHashMap<String, Device>()
    private var secrets: String? = null // hsc1 ciphertext of {"logins":[...],"opensubtitles":{...},"tmdb":{...}}
    val leases = LinkedHashMap<String, Lease>()
    /** Problem reports from TVs (redacted on the TV, at most 64 KB each), newest last; memory only in the app hub. */
    val reports = ArrayDeque<Pair<String, String>>()
    var movedTo: String? = null; private set
    /**
     * 1.38: the household PIN on a TV's built-in hub, hsc1 ciphertext of {"salt","hash"}. Kept in the hub state, not in
     * the secrets (the secrets merge on Settings saves and hub moves keeps only logins and keys). Made and cleared only
     * by [createPinHere] and [resetPinHere], which the hub TV's own Settings calls directly: there is no request that
     * reaches them, so no other TV (and nothing on the network) can make, change or clear it. Priority stays a Pi hub
     * feature.
     */
    private var adminPin: String? = null
    var movedHubId: String? = null; private set
    var replaces: String? = null; private set

    private val codes = HashMap<String, Pair<String, Long>>() // purpose -> (hsc1 code, expires)
    private val attempts = LinkedHashMap<String, ArrayDeque<Long>>()
    private val wrong = ArrayDeque<Long>()
    var pairingClosed = false; private set
    private val nonces = HashMap<String, HashMap<String, Long>>() // device -> nonce -> when it can no longer replay
    /** Nonces of requests stamped ahead of this hub's clock ("device|nonce" -> until): saved with the state, because
     *  after a restart `started` doesn't cover them yet (P-M3). */
    private val futureNonces = LinkedHashMap<String, Long>()
    /** Requests stamped before this start are refused: the nonce cache is new, so it can't vouch for them. */
    private val started = clock()
    private val invites = ArrayList<Invite>()
    private val pending = LinkedHashMap<String, Pending>()
    private val runs = LinkedHashMap<String, Run>()       // v3 pairing runs by sid
    private val approved = LinkedHashMap<String, Run>()   // v3 invite runs by rid
    private val inviteResults = LinkedHashMap<String, String>()
    private var ident: Ident = newIdent()
    val unpairedSeen = LinkedHashMap<String, Long>()
    private val status = HashMap<String, Map<String, Any?>>()
    private var syncs = 0

    /** Called when another hub took over: the in-app hub becomes a normal device of it with these credentials. */
    var onMoved: ((url: String, deviceId: String?, secret: String?, hubId: String?) -> Unit)? = null

    companion object {
        const val VERSION = 3
        const val NONCE_CAP = 4096
        const val PREAUTH_CAP = 16 * 1024
        const val PAIR_TTL = 2 * 60_000L
        /** Fields that carry secrets, sealed to the hub's box key and bound to the request (never plain). */
        val SEALED = mapOf("/v1/logins/add" to "login_enc", "/v1/admin/keys" to "value_enc", "/v1/admin/invite/approve" to "code_enc",
            "/v1/streams/household" to "edit_enc")
        const val CODE_TTL = 10 * 60_000L
        const val LEASE_TTL = 45_000L
        const val PAIR_PER_MINUTE = 5
        const val WRONG_BUDGET = 20
        const val WRONG_WINDOW = 3_600_000L
        const val SIG_WINDOW = 10 * 60_000L
        /** How far ahead of the hub's clock a request may be stamped (P-M3); clients retry on bad_time with its time. */
        const val FUTURE_SKEW = 60_000L
        const val INVITE_TTL = 72 * 3_600_000L
        const val INVITE_REQ_TTL = 10 * 60_000L
        const val PENDING_CAP = 10
        /** 1.38 review M1: live pairing runs one address may hold (of [PENDING_CAP] in all), as on the Pi hub. */
        const val PAIR_RUNS_PER_ADDR = 2
        const val UNPAIRED_CAP = 20
        const val STATUS_TTL = 10 * 60_000L
        const val TOMBSTONE_TTL = 30 * 86_400_000L
        const val LAST_SEEN_EVERY = 60_000L
        val PURPOSES = linkedMapOf("device" to "device", "admin" to "admin", "move" to "hub")
        /** The household PIN: 4 to 8 digits, kept as PBKDF2-SHA256 (the Pi hub's KDF_ITER), encrypted at rest. */
        val PIN_RE = Regex("[0-9]{4,8}")
        const val PIN_KDF_ITER = 100_000

        fun pinHash(pin: String, salt: ByteArray): String {
            val spec = javax.crypto.spec.PBEKeySpec(pin.toCharArray(), salt, PIN_KDF_ITER, 256)
            try { return HubSig.hex(javax.crypto.SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded) }
            finally { spec.clearPassword() }
        }

        fun clean(s: String?, n: Int = 40) = (s ?: "").replace(Regex("[\\x00-\\x1f\\x7f-\\x9f]"), "").take(n)
    }

    private fun newId(n: Int = 16) = HubSig.hex(ByteArray(n).also { random.nextBytes(it) })

    @Synchronized fun recordCount() = records.values.count { !it.first.deleted }
    @Synchronized fun allRecords(): List<Record> = records.values.map { it.first }
    @Synchronized fun deviceList(): List<Device> = devices.values.toList()
    val signPub get() = ident.signPub
    val boxPub get() = ident.boxPub
    val fingerprint get() = PairingV3.fingerprint(ident.signPub, ident.boxPub)
    private fun identity(): List<Pair<String, Any?>> = listOf("hub_id" to hubId, "name" to name, "sign_pub" to ident.signPub, "box_pub" to ident.boxPub, "fingerprint" to fingerprint)

    private fun newIdent(): Ident {
        val s = PairingV3.newKeyPair(); val b = PairingV3.newKeyPair()
        return Ident(s.private, b.private, PairingV3.spki(s.public), PairingV3.spki(b.public))
    }

    private fun identJson() = Hsc1.encrypt(secretKey, Json.obj("sign" to PairingV3.pkcs8(ident.sign), "box" to PairingV3.pkcs8(ident.box),
        "sign_pub" to ident.signPub, "box_pub" to ident.boxPub).toByteArray())

    /** How much body the server may read before the signature can be checked (N-H2): small unless the head names
     *  a known device with a fresh time, and then only on the routes that need more. The export is a GET. */
    @Synchronized fun bodyCap(path: String, headers: Map<String, String>): Int {
        val want = when (path.substringBefore('?').trimEnd('/')) { "/v1/sync" -> 256 * 1024; "/v1/reports" -> 64 * 1024; else -> PREAUTH_CAP }
        if (want == PREAUTH_CAP) return want
        val ts = headers["x-ce-ts"]?.takeIf { it.matches(Regex("[0-9]{1,15}")) }?.toLong() ?: return PREAUTH_CAP
        return if (headers["x-ce-device"] in devices && kotlin.math.abs(clock() - ts) <= SIG_WINDOW) want else PREAUTH_CAP
    }

    // ---------------------------------------------------------------- codes (the purpose sets the role, never the device)

    /** A fresh 8-digit code for [purpose] ("device", "admin" or "move"). Also reopens pairing after the wrong-guess budget. */
    @Synchronized fun newCode(purpose: String = "device"): String {
        codes.clear(); runs.clear() // v3: one live code at a time
        val c = HubSig.code(random)
        codes[purpose] = Hsc1.encrypt(secretKey, c.toByteArray()) to clock() + CODE_TTL
        wrong.clear(); pairingClosed = false
        return c
    }

    /** The code shown on this hub's own screen for pairing a TV; a new one when it expired or was used. */
    @Synchronized fun currentCode(): String = activeCode("device") ?: if (pairingClosed) "" else {
        // A screen asking for the code mints one, but never reopens pairing or forgets wrong guesses (N-L5).
        val c = HubSig.code(random)
        codes.clear(); runs.clear()
        codes["device"] = Hsc1.encrypt(secretKey, c.toByteArray()) to clock() + CODE_TTL
        c
    }

    private fun activeCode(purpose: String): String? {
        val (enc, exp) = codes[purpose] ?: return null
        if (clock() > exp) return null
        return Hsc1.decrypt(secretKey, enc)?.let { String(it) }
    }

    private fun wrongGuess() {
        val now = clock()
        while (wrong.isNotEmpty() && now - wrong.first() >= WRONG_WINDOW) wrong.removeFirst()
        wrong.addLast(now)
        if (wrong.size >= WRONG_BUDGET) { pairingClosed = true; codes.clear() }
    }

    private fun rateOk(source: String, limit: Int = PAIR_PER_MINUTE): Boolean {
        val now = clock()
        val q = attempts.remove(source) ?: ArrayDeque()
        while (q.isNotEmpty() && now - q.first() > 60_000) q.removeFirst()
        attempts[source] = q
        while (attempts.size > 1000) attempts.remove(attempts.keys.first())
        if (q.size >= limit) return false
        q.addLast(now)
        return true
    }

    // ---------------------------------------------------------------- secrets

    @Synchronized fun readSecrets(): Map<*, *> = secrets?.let { Hsc1.decrypt(secretKey, it) }?.let { Json.parseObj(String(it)) } ?: emptyMap<String, Any>()
    @Synchronized fun writeSecrets(json: String) { secrets = Hsc1.encrypt(secretKey, json.toByteArray()); save() }
    fun logins(): List<Map<*, *>> = (readSecrets()["logins"] as? List<*>)?.filterIsInstance<Map<*, *>>().orEmpty()
    /** The pool as [list], with the household's keys left alone (SyncManager: becoming the hub, and stopping). */
    @Synchronized fun setLogins(list: List<Map<String, Any?>>) = writeSecrets(secretsWith("logins" to list))
    private fun secretsWith(vararg changes: Pair<String, Any?>): String {
        val m = LinkedHashMap<String, Any?>(); readSecrets().forEach { (k, v) -> m[k.toString()] = v }
        changes.forEach { (k, v) -> m[k] = v }
        return Json.obj(m.entries.map { it.key to it.value })
    }

    // ---------------------------------------------------------------- requests

    private fun err(status: Int, code: String, vararg extra: Pair<String, Any?>) = HubResponse(status, Json.obj(listOf("error" to code) + extra))
    private fun ok(vararg pairs: Pair<String, Any?>) = HubResponse(200, Json.obj(*pairs))

    private fun keyOf(d: Device): ByteArray? = Hsc1.decrypt(secretKey, d.keyEnc)

    private fun verify(method: String, path: String, h: Map<String, String>, body: ByteArray): Pair<Ctx?, HubResponse?> {
        val did = h["x-ce-device"]; val ts = h["x-ce-ts"]; val nonce = h["x-ce-nonce"]; val sig = h["x-ce-sig"]
        if (did == null || ts == null || nonce == null || sig == null || !nonce.matches(Regex("[0-9a-f]{16,64}")) || !ts.matches(Regex("[0-9]{1,15}")))
            return null to err(401, "unauthorized")
        val dev = devices[did] ?: return null to err(401, "unauthorized")
        val key = keyOf(dev) ?: return null to err(401, "unauthorized")
        if (!HubSig.eq(HubSig.requestSig(key, method, path, ts, nonce, body), sig)) return null to err(401, "unauthorized")
        val now = clock(); val t = ts.toLong()
        if (now - t > SIG_WINDOW || t - now > FUTURE_SKEW || t < started) return null to err(401, "bad_time", "now" to now)
        val seen = nonces.getOrPut(did) { HashMap() }
        if (seen.size > NONCE_CAP / 2) seen.entries.removeAll { it.value < now }
        if ((seen[nonce] ?: -1) >= now) return null to err(401, "replay")
        if (seen.size >= NONCE_CAP) return null to err(429, "too_many_requests") // never forget a live nonce to make room
        seen[nonce] = maxOf(t, now) + SIG_WINDOW
        if (t > now) { futureNonces.values.removeAll { it < now }; futureNonces["$did|$nonce"] = seen[nonce]!!; save() }
        if (now - dev.lastSeen > LAST_SEEN_EVERY) dev.lastSeen = now // written with the next real change, not on every request
        return Ctx(dev, key, nonce) to null
    }

    /** One request. [headers] keys are lowercase. The answer to a signed request is signed. */
    @Synchronized
    fun handle(method: String, path: String, headers: Map<String, String>, body: String, source: InetAddress): HubResponse {
        val bytes = body.toByteArray(Charsets.UTF_8)
        val (r, ctx) = route0(method, path, headers, bytes, source)
        return if (ctx == null) r else r.copy(sig = HubSig.responseSig(ctx.key, ctx.nonce, r.status, r.json.toByteArray(Charsets.UTF_8)))
    }

    private fun route0(method: String, path: String, headers: Map<String, String>, body: ByteArray, source: InetAddress): Pair<HubResponse, Ctx?> {
        if (!HubNet.allowed(source)) return err(403, "not_allowed") to null
        val p = path.substringBefore('?').trimEnd('/')
        val ip = source.hostAddress ?: "?"
        if (method == "GET" && p == "/v1/hello") return HubResponse(200, Json.obj(identity() + listOf("service" to "catseye-hub", "version" to VERSION, "now" to clock()))) to null
        val m: Map<*, *>? = if (body.isEmpty()) emptyMap<String, Any>() else Json.parseObj(String(body, Charsets.UTF_8))
        when {
            method == "POST" && p == "/v1/pair" -> return err(410, "upgrade_needed", "version" to VERSION) to null
            method == "POST" && p == "/v1/pair/start" -> return pairStart(m, ip) to null
            method == "POST" && p == "/v1/pair/finish" -> return pairFinish(m, ip) to null
            method == "POST" && p == "/v1/invite/finish" -> return inviteFinish(m, ip) to null
            method == "GET" && p == "/v1/invites" -> return listInvites(query(path, "name"), ip) to null
            method == "POST" && p == "/v1/invite/request" -> return inviteRequest(m, ip) to null
            method == "POST" && p == "/v1/invite/pickup" -> return invitePickup(m, ip) to null
        }
        val (ctx, e) = verify(method, path, headers, body)
        if (ctx == null) return e!! to null
        if (movedTo != null && !(ctx.dev.role == "hub" && (p == "/v1/admin/export" || p == "/v1/admin/moved")))
            return err(409, "moved", "moved_to" to movedTo, "hub_id" to movedHubId) to ctx
        if (m == null) return err(400, "bad_request") to ctx
        val field = SEALED[p] ?: return route(ctx, method, p, path, m) to ctx
        // Secrets travel sealed to this hub's box key, bound to this one request, never in a plain body.
        // 1.38 review L1: a PIN (or new PIN) beside a valid seal is refused too, never merged in from the clear.
        if (listOf("password", "value", "code", "pin", "new_pin").any { it in m } || field !in m) return err(400, "seal_required") to ctx
        val inner = PairingV3.open(ident.box, PairingV3.loadPublic(ident.boxPub)!!, Json.s(m, field), PairingV3.aad(p, ctx.nonce))
            ?.let { Json.parseObj(String(it, Charsets.UTF_8)) } ?: return err(400, "bad_seal") to ctx
        return route(ctx, method, p, path, m.filterKeys { it != field } + inner) to ctx
    }

    private fun query(path: String, name: String): String =
        path.substringAfter('?', "").split('&').firstOrNull { it.startsWith("$name=") }?.substringAfter('=')
            ?.let { runCatching { java.net.URLDecoder.decode(it, "UTF-8") }.getOrNull() }.orEmpty()

    private fun route(c: Ctx, method: String, p: String, path: String, m: Map<*, *>): HubResponse {
        val dev = c.dev
        fun enc(json: String) = Hsc1.encrypt(HubSig.payloadKey(c.key, c.nonce), json.toByteArray())
        return when {
            method == "GET" && p == "/v1/prove" -> HubResponse(200, Json.obj(identity() + listOf("ok" to true, "now" to clock())))
            // 1.9 Bets and Fantasy come only from a Pi hub's feeds fetcher; a TV's built-in hub never has them.
            p.startsWith("/v1/feeds/") -> err(404, "not_configured")
            method == "POST" && p == "/v1/sync" -> sync(dev, m)
            method == "POST" && p == "/v1/lease" -> lease(c, m)
            method == "POST" && p == "/v1/lease/heartbeat" -> heartbeat(dev, m)
            method == "POST" && p == "/v1/lease/release" -> {
                leases[Json.s(m, "lease_id")]?.takeIf { it.deviceId == dev.id }?.let { leases.remove(it.id) }
                ok("ok" to true)
            }
            method == "GET" && p == "/v1/logins" -> ok("logins" to visibleTo(dev, logins()).map { l ->
                mapOf("id" to Json.s(l, "id"), "label" to Json.s(l, "label"), "host" to runCatching { URI(Json.s(l, "server")).host }.getOrNull())
            })
            method == "POST" && p == "/v1/logins/add" -> addLogin(m, dev)
            // 1.38: a built-in hub's PIN is made at the hub TV only (createPinHere), never over a request, whoever asks.
            method == "POST" && p == "/v1/streams/household" -> when {
                Json.s(m, "op") in setOf("create_pin", "set_pin", "change_pin", "remove_pin") || "new_pin" in m -> err(403, "pin_admin_only")
                else -> err(404, "not_found") // priority and the household edits stay Pi hub features
            }
            method == "POST" && p == "/v1/logins/remove" && dev.role != "admin" -> err(403, "admin_role_needed") // H1
            method == "POST" && p == "/v1/logins/remove" -> {
                val before = logins()
                val after = before.filter { Json.s(it, "id") != Json.s(m, "id") }
                writeSecrets(secretsWith("logins" to after))
                ok("ok" to true, "removed" to before.size - after.size)
            }
            method == "GET" && p == "/v1/keys" -> {
                val s = readSecrets()
                ok("keys_enc" to enc(Json.obj(listOf("opensubtitles", "tmdb").filter { s[it] != null }.map { it to s[it] })))
            }
            method == "POST" && p == "/v1/status" -> {
                status[dev.id] = listOf("screen", "title", "profile", "version").associateWith { clean(Json.s(m, it), 120) } + ("at" to clock())
                ok("ok" to true)
            }
            method == "POST" && p == "/v1/reports" -> {
                val id = "${clock()}-${dev.name.filter { it.isLetterOrDigit() }.take(20).ifEmpty { "tv" }}.json"
                reports.addLast(id to Json.obj("device" to dev.name, "received" to clock(), "report" to Json.Raw(Json.obj(m.entries.map { it.key.toString() to it.value }))))
                while (reports.size > 50) reports.removeFirst()
                ok("ok" to true, "id" to id)
            }
            p == "/v1/admin/export" || p == "/v1/admin/moved" -> when {
                dev.role != "hub" -> err(403, "hub_role_needed")
                p == "/v1/admin/export" -> export(c)
                else -> moved(c, m)
            }
            p.startsWith("/v1/admin/") -> if (dev.role != "admin") err(403, "admin_role_needed") else when {
                method == "GET" && p == "/v1/admin/status" -> HubResponse(200, adminStatus())
                method == "POST" && p == "/v1/admin/devices/rename" -> renameDevice(Json.s(m, "device"), Json.s(m, "name"))
                method == "GET" && p == "/v1/admin/devices" -> ok("devices" to devices.values.map { mapOf("id" to it.id, "name" to it.name, "role" to it.role, "last_seen" to it.lastSeen) })
                method == "GET" && p == "/v1/admin/secrets" -> ok("secrets_enc" to enc(Json.obj(readSecrets().entries.map { it.key.toString() to it.value })))
                method == "POST" && p == "/v1/admin/keys" -> {
                    val n = Json.s(m, "name")
                    if (n !in setOf("opensubtitles", "tmdb") || (m["value"] != null && m["value"] !is Map<*, *>)) err(400, "bad_key")
                    else { writeSecrets(secretsWith(n!! to m["value"])); ok("ok" to true) }
                }
                method == "POST" && p == "/v1/admin/invite" -> createInvite(m)
                method == "POST" && p == "/v1/admin/logins/approve" -> {
                    val id = Json.s(m, "id"); var n = 0
                    writeSecrets(secretsWith("logins" to logins().map { l -> if (Json.s(l, "id") == id) { n++; l.filterKeys { it != "shared_by" } } else l }))
                    ok("ok" to true, "approved" to n)
                }
                method == "GET" && p == "/v1/admin/invites" -> {
                    val now = clock()
                    ok("invites" to liveInvites().map { mapOf("device_name" to it.deviceName, "expires" to it.expires) },
                        "pending" to pending.values.map { mapOf("device_name" to it.deviceName, "age_s" to (now - it.at) / 1000) },
                        "unpaired_seen" to unpairedSeen.map { mapOf("name" to it.key, "at" to it.value) },
                        "results" to inviteResults.map { mapOf("device_name" to it.key, "result" to it.value) })
                }
                method == "POST" && p == "/v1/admin/invite/approve" -> inviteApprove(m)
                method == "GET" && p == "/v1/admin/reports" -> {
                    val id = query(path, "id")
                    ok("reports" to reports.filter { id.isEmpty() || it.first == id }.takeLast(20).map { (rid, json) ->
                        val r = Json.parseObj(json) ?: emptyMap<String, Any>()
                        val rep = r["report"] as? Map<*, *> ?: emptyMap<String, Any>()
                        if (id.isNotEmpty()) Json.Raw(Json.obj(r.entries.map { it.key.toString() to it.value } + ("id" to rid)))
                        else mapOf("id" to rid, "device" to clean(Json.s(r, "device")), "received" to r["received"], "app" to clean(Json.s(rep, "app")),
                            "version" to clean(Json.s(rep, "version"), 20), "summary" to clean(Json.s(rep, "summary"), 120))
                    })
                }
                else -> err(404, "not_found")
            }
            else -> err(404, "not_found")
        }
    }

    // ---------------------------------------------------------------- pairing

    private fun mint(name: String?, role: String, wantId: String?): Pair<String, String> {
        val id = wantId?.takeIf { it.matches(Regex("[A-Za-z0-9_-]{8,64}")) && it !in devices } ?: newId(8)
        val secret = newId(32)
        devices[id] = Device(id, clean(name).ifBlank { "Device" }, Hsc1.encrypt(secretKey, HubSig.deviceKey(secret)), role, clock())
        save()
        return id to secret
    }

    // ---------------------------------------------------------------- pairing v3 (docs/design/pairing-v3.md)

    /** The hub's half of one SPEKE run: its public value and identity signature (no confirm value before the device's). */
    private fun runAnswer(kind: String, sid: String, aHex: String?, code: String, purpose: String, name: String?, wantId: String?, codeRef: String? = null, src: String? = null): Run? {
        val a = PairingV3.dec(aHex) ?: return null
        val run = PairingV3.Run(code, kind, sid, random)
        val t = PairingV3.transcript(kind, sid, aHex!!, run.publicHex, hubId, ident.signPub, ident.boxPub)
        val answer = Json.obj(identity() + listOf("sid" to sid, "b" to run.publicHex, "sig" to PairingV3.sign(ident.sign, t)))
        return Run(t, PairingV3.keys(run.shared(a), t), clock(), purpose, name, wantId, answer, codeRef, src)
    }

    private fun done(r: Run, id: String, secret: String, role: String): HubResponse {
        val enc = Hsc1.encrypt(r.keys.seal, secret.toByteArray())
        return ok("device_id" to id, "hub_id" to hubId, "name" to name, "role" to role, "secret_enc" to enc,
            "mac" to PairingV3.doneMac(r.keys.hubKey, r.t, id, hubId, role, enc))
    }

    private fun pairStart(m: Map<*, *>?, ip: String): HubResponse {
        if (!rateOk(ip)) return err(429, "too_many_attempts")
        if (pairingClosed) return err(423, "pairing_closed")
        val sid = Json.s(m, "sid")?.takeIf { it.matches(Regex("[0-9a-f]{32}")) } ?: return err(400, "bad_request")
        val (purpose, code) = PURPOSES.keys.firstNotNullOfOrNull { p -> activeCode(p)?.let { p to it } } ?: return err(403, "no_code")
        expireRuns()
        // 1.38 review M1: a per-address cap, then the total; both refuse and never evict a run already started.
        if (runs.values.count { it.src == ip } >= PAIR_RUNS_PER_ADDR || runs.size >= PENDING_CAP) return err(429, "too_many_attempts")
        val run = runAnswer("pair", sid, Json.s(m, "a"), code, purpose, Json.s(m, "device_name"), Json.s(m, "device_id"), codes[purpose]?.first, ip) ?: return err(400, "bad_request")
        runs[sid] = run
        return HubResponse(200, run.answer)
    }

    /** 1.38 review M1: a run started and never finished counts as a wrong guess, so holding slots open closes pairing
     *  visibly (a new code on the hub TV reopens it) instead of jamming it. */
    private fun expireRuns() {
        val now = clock()
        val gone = runs.entries.filter { now - it.value.at > PAIR_TTL }.map { it.key }
        gone.forEach { runs.remove(it) }
        repeat(gone.size) { wrongGuess() }
    }

    private fun pairFinish(m: Map<*, *>?, ip: String): HubResponse {
        if (!rateOk("fin:$ip", 10)) return err(429, "too_many_attempts")
        expireRuns()
        val r = runs.remove(Json.s(m, "sid") ?: "") ?: return err(410, "run_gone")
        if (pairingClosed) return err(423, "pairing_closed")
        // Tied to the exact code it started on: a new, used or expired code ends the run (P-M2).
        if (activeCode(r.purpose) == null || codes[r.purpose]?.first != r.codeRef) return err(410, "run_gone")
        if (!HubSig.eq(Json.s(m, "confirm"), r.keys.devConfirm)) { wrongGuess(); return err(403, "wrong_code") }
        codes.remove(r.purpose); runs.clear()
        val role = PURPOSES[r.purpose]!!
        val (id, secret) = mint(r.name, role, r.wantId)
        return done(r, id, secret, role)
    }

    /** Admin: rename a device by id or current name (1.17; same rules as the Pi hub's rename_device). */
    private fun renameDevice(ref: String?, newName: String?): HubResponse {
        val n = clean(newName).trim()
        if (ref.isNullOrBlank() || n.isEmpty()) return err(400, "bad_request")
        val hit = devices.values.filter { it.id == ref }.ifEmpty { devices.values.filter { it.name == ref } }
        if (hit.isEmpty()) return err(404, "no_device")
        if (hit.size > 1) return err(409, "ambiguous")
        val d = hit.first()
        if (devices.values.any { it.name == n && it.id != d.id }) return err(409, "name_taken")
        devices[d.id] = d.copy(name = n)
        save()
        return ok("ok" to true, "id" to d.id, "name" to n)
    }

    private fun adminStatus(): String {
        expireLeases()
        val now = clock()
        val labels = logins().associate { Json.s(it, "id") to Json.s(it, "label") }
        return Json.obj(
            "hub" to mapOf("name" to name, "hub_id" to hubId, "version" to VERSION, "fingerprint" to fingerprint),
            "devices" to devices.values.map { d -> mapOf("id" to d.id, "name" to d.name, "role" to d.role, "last_seen" to d.lastSeen, "now" to status[d.id]?.takeIf { now - (it["at"] as Long) <= STATUS_TTL }) },
            "leases" to leases.values.map { mapOf("device" to it.deviceName, "login" to (labels[it.loginId] ?: "Login"), "purpose" to it.purpose, "seconds_left" to maxOf(0, (it.expires - now) / 1000)) },
            "logins" to logins().size, "pairing_closed" to pairingClosed,
        )
    }

    // ---------------------------------------------------------------- invites

    private fun liveInvites(): List<Invite> { val now = clock(); invites.removeAll { it.used || it.expires <= now }; return invites }
    private fun inviteFor(name: String?): Invite? { val n = clean(name).lowercase(); return if (n.isEmpty()) null else liveInvites().firstOrNull { it.deviceName.lowercase() == n } }

    private fun createInvite(m: Map<*, *>): HubResponse {
        val n = clean(Json.s(m, "device_name")).ifBlank { return err(400, "device_name_needed") }
        invites.removeAll { it.deviceName.lowercase() == n.lowercase() }
        val inv = Invite(n, clock() + INVITE_TTL); invites += inv
        unpairedSeen.remove(n)
        save()
        return ok("device_name" to n, "expires" to inv.expires, "fingerprint" to fingerprint)
    }

    private fun listInvites(name: String, ip: String): HubResponse {
        if (!rateOk("list:$ip", 12)) return err(429, "too_many_attempts")
        val n = clean(name)
        if (n.isNotEmpty()) { unpairedSeen.remove(n); unpairedSeen[n] = clock(); while (unpairedSeen.size > UNPAIRED_CAP) unpairedSeen.remove(unpairedSeen.keys.first()) }
        return ok("hub_name" to this.name, "fingerprint" to fingerprint, "invite" to (inviteFor(n) != null))
    }

    private fun inviteRequest(m: Map<*, *>?, ip: String): HubResponse {
        if (!rateOk("inv:$ip")) return err(429, "too_many_attempts")
        if (pairingClosed) return err(423, "pairing_closed")
        val rid = Json.s(m, "rid"); val a = Json.s(m, "a")
        if (rid == null || !rid.matches(Regex("[0-9a-f]{32}")) || PairingV3.dec(a) == null) return err(400, "bad_request")
        if (inviteFor(Json.s(m, "device_name")) == null) return err(404, "no_invite")
        val now = clock()
        pending.entries.removeAll { now - it.value.at > INVITE_REQ_TTL }
        pending[rid] = Pending(clean(Json.s(m, "device_name")), Json.s(m, "device_id"), a!!, now)
        while (pending.size > PENDING_CAP) pending.remove(pending.keys.first())
        return HubResponse(202, Json.obj("ok" to true))
    }

    /** The admin typed the TV's code: each live request gets the hub's half of a run under it. Only the TV that
     *  showed the code can finish (anyone else gets one online guess); the result shows in /v1/admin/invites. */
    private fun inviteApprove(m: Map<*, *>): HubResponse {
        if (pairingClosed) return err(423, "pairing_closed")
        val code = (Json.s(m, "code") ?: "").filter { it in '0'..'9' }
        if (code.length != 8) return err(400, "bad_code")
        val now = clock()
        pending.entries.removeAll { now - it.value.at > INVITE_REQ_TTL || inviteFor(it.value.deviceName) == null }
        var staged = 0
        for ((rid, req) in pending.entries.toList()) {
            approved[rid] = runAnswer("invite", rid, req.a, code, "device", req.deviceName, req.deviceId) ?: continue
            inviteResults.remove(req.deviceName)
            staged++
        }
        if (staged == 0) return err(404, "no_request")
        return HubResponse(202, Json.obj("staged" to staged, "fingerprint" to fingerprint))
    }

    private fun invitePickup(m: Map<*, *>?, ip: String): HubResponse {
        if (!rateOk("pickup:$ip", 30)) return err(429, "too_many_attempts")
        val rid = Json.s(m, "rid") ?: return err(400, "bad_request")
        val now = clock()
        approved.entries.removeAll { now - it.value.at > PAIR_TTL }
        approved[rid]?.let { return HubResponse(200, it.answer) }
        return if (rid in pending) HubResponse(202, Json.obj("pending" to true)) else err(410, "invite_gone")
    }

    private fun inviteFinish(m: Map<*, *>?, ip: String): HubResponse {
        if (!rateOk("fin:$ip", 10)) return err(429, "too_many_attempts")
        val rid = Json.s(m, "rid") ?: return err(400, "bad_request")
        val r = approved.remove(rid) ?: return err(410, "invite_gone")
        pending.remove(rid)
        val n = r.name ?: ""
        if (pairingClosed) return err(423, "pairing_closed") // closed after approval: the run is dead, its confirm unchecked (P-M4)
        if (clock() - r.at > PAIR_TTL) return err(410, "invite_gone") // approved too long ago (P-M4)
        fun result(v: String) { inviteResults.remove(n); inviteResults[n] = v; while (inviteResults.size > PENDING_CAP) inviteResults.remove(inviteResults.keys.first()) }
        if (!HubSig.eq(Json.s(m, "confirm"), r.keys.devConfirm)) { wrongGuess(); result("wrong_code"); return err(403, "wrong_code") }
        val inv = inviteFor(n) ?: return err(410, "invite_gone")
        val (id, secret) = mint(n, "device", r.wantId)
        pending.entries.removeAll { it.value.deviceName.lowercase() == n.lowercase() }
        approved.entries.removeAll { it.value.name?.lowercase() == n.lowercase() }
        inv.used = true
        unpairedSeen.remove(n)
        result("joined")
        save()
        return done(r, id, secret, "device")
    }

    // ---------------------------------------------------------------- logins (per item, so concurrent edits never lose each other)

    /** A TV sees the household logins plus the ones it shared itself; an admin sees all. */
    private fun visibleTo(dev: Device, logins: List<Map<*, *>>) = logins.filter { dev.role == "admin" || Json.s(it, "shared_by").let { by -> by == null || by == dev.id } }

    /** An admin adds to the pool. A TV may share its own login ("Share them"), but it stays that TV's until an
     *  admin approves it: other TVs never lease it, and it can't replace an existing login (H1). */
    private fun addLogin(m: Map<*, *>, dev: Device): HubResponse {
        val byTv = dev.role != "admin"
        val server = Json.s(m, "server")?.trim().orEmpty(); val user = Json.s(m, "username").orEmpty(); val pw = Json.s(m, "password").orEmpty()
        if (server.isEmpty() || user.isEmpty() || server.length > 300 || user.length > 200 || pw.length > 300) return err(400, "bad_login")
        val logins = logins()
        val id = Json.s(m, "id")?.takeIf { it.matches(Regex("[0-9a-f]{6,32}")) } ?: newId(6)
        logins.firstOrNull { Json.s(it, "id") == id }?.let { same ->
            return if (byTv && Json.s(same, "shared_by") != dev.id) err(409, "id_taken") else ok("ok" to true, "id" to id)
        }
        val label = clean(Json.s(m, "label")).ifBlank { "Login ${logins.size + 1}" }
        val new = mapOf("id" to id, "label" to label, "server" to server, "username" to user, "password" to pw) + (if (byTv) mapOf("shared_by" to dev.id) else emptyMap())
        writeSecrets(secretsWith("logins" to logins + new))
        return ok("ok" to true, "id" to id)
    }

    // ---------------------------------------------------------------- sync

    private fun sync(dev: Device, m: Map<*, *>): HubResponse {
        val now = clock()
        val deviceNow = Json.l(m, "now") ?: now
        val incoming = Json.recordsFrom(m["changes"]).filter { it.key.length <= 512 && (it.value?.length ?: 0) <= 16_384 }
            .map { Merge.correctSkew(it, deviceNow, now, dev.id) }
        val tmp = HashMap<String, Record>(); records.forEach { (k, v) -> tmp[k] = v.first }
        for (r in Merge.apply(tmp, incoming)) records[r.key] = r to ++seq
        val cursor = (Json.l(m, "cursor") ?: 0).coerceAtLeast(0)
        val sentKeys = incoming.map { it.key }.toSet()
        // Everything newer than the device's cursor, plus the hub's version of whatever it just sent (authoritative timestamps).
        val out = records.values.filter { it.second > cursor || it.first.key in sentKeys }.map { it.first }
        dev.cursor = cursor
        if (++syncs % 200 == 0) gc()
        if (incoming.isNotEmpty()) save()
        return HubResponse(200, Json.obj("hub_id" to hubId, "now" to now, "cursor" to seq, "changes" to Json.Raw(out.joinToString(",", "[", "]") { Json.recordToJson(it) })))
    }

    /** Tombstones older than 30 days that every device has synced past. */
    @Synchronized fun gc(): Int {
        val low = devices.values.filter { it.role == "device" }.minOfOrNull { it.cursor } ?: return 0
        val cut = clock() - TOMBSTONE_TTL
        val gone = records.values.filter { it.first.deleted && it.first.ts < cut && it.second <= low }.map { it.first.key }
        gone.forEach { records.remove(it) }
        if (gone.isNotEmpty()) save()
        return gone.size
    }

    // ---------------------------------------------------------------- leases

    private fun expireLeases() { val now = clock(); leases.values.removeAll { it.expires < now } }

    private fun lease(c: Ctx, m: Map<*, *>): HubResponse {
        expireLeases()
        val logins = visibleTo(c.dev.copy(role = "device"), logins())
        if (logins.isEmpty()) return err(404, "no_logins")
        // 1.39.1 N2 (as the Pi hub): the same ask id from the same TV gets back the lease its lost answer granted.
        val ask = Json.s(m, "ask_id")?.takeIf { it.length in 8..64 }
        if (ask != null) leases.values.firstOrNull { it.deviceId == c.dev.id && it.askId == ask }?.let { l ->
            val again = logins.firstOrNull { Json.s(it, "id") == l.loginId }
            if (again != null) {
                val login = Json.obj(listOf("id", "label", "server", "username", "password").map { it to Json.s(again, it) })
                return ok("lease_id" to l.id, "login_id" to l.loginId, "ttl" to LEASE_TTL / 1000,
                    "login_enc" to Hsc1.encrypt(HubSig.payloadKey(c.key, c.nonce), login.toByteArray()))
            }
        }
        val exclude = (m["exclude"] as? List<*>)?.mapNotNull { it as? String }.orEmpty().toSet()
        val held = leases.values.map { it.loginId }.toSet()
        val want = Json.s(m, "login_id")
        val pick = if (want != null) logins.filter { Json.s(it, "id") == want } else logins
        val free = pick.firstOrNull { val id = Json.s(it, "id"); id != null && id !in held && id !in exclude }
            ?: return err(409, "busy", "holders" to leases.values.map { mapOf("device" to it.deviceName, "purpose" to it.purpose) })
        val l = Lease(newId(12), Json.s(free, "id")!!, c.dev.id, c.dev.name, clock() + LEASE_TTL, clean(Json.s(m, "purpose") ?: "play", 20), ask)
        leases[l.id] = l
        val login = Json.obj(listOf("id", "label", "server", "username", "password").map { it to Json.s(free, it) })
        return ok("lease_id" to l.id, "login_id" to l.loginId, "ttl" to LEASE_TTL / 1000,
            "login_enc" to Hsc1.encrypt(HubSig.payloadKey(c.key, c.nonce), login.toByteArray()))
    }

    private fun heartbeat(dev: Device, m: Map<*, *>): HubResponse {
        expireLeases()
        val l = leases[Json.s(m, "lease_id")]?.takeIf { it.deviceId == dev.id } ?: return err(410, "lease_gone")
        l.expires = clock() + LEASE_TTL
        return ok("ok" to true, "ttl" to LEASE_TTL / 1000)
    }

    // ---------------------------------------------------------------- moving

    /** Everything a new hub needs. Device keys and secrets travel encrypted for the new hub only. */
    private fun export(c: Ctx): HubResponse {
        val devs = devices.values.filter { it.role != "hub" }.mapNotNull { d -> keyOf(d)?.let { mapOf("id" to d.id, "name" to d.name, "role" to d.role, "key" to String(it)) } }
        val private = Json.obj("devices" to devs, "secrets" to Json.Raw(Json.obj(readSecrets().entries.map { it.key.toString() to it.value })))
        return HubResponse(200, Json.obj("hub_id" to hubId, "name" to name,
            "records" to Json.Raw(records.values.joinToString(",", "[", "]") { Json.recordToJson(it.first) }),
            "private_enc" to Hsc1.encrypt(HubSig.payloadKey(c.key, c.nonce), private.toByteArray())))
    }

    private fun moved(c: Ctx, m: Map<*, *>): HubResponse {
        val to = Json.s(m, "moved_to")
        if (!HubNet.privateUrl(to)) return err(400, "moved_to_not_private")
        movedTo = to; movedHubId = Json.s(m, "hub_id")
        leases.clear()
        save()
        // A new in-app hub hands this (old, in-app) hub its own device credentials, encrypted for it.
        val creds = Json.s(m, "device_enc")?.let { Hsc1.decrypt(HubSig.payloadKey(c.key, c.nonce), it) }?.let { Json.parseObj(String(it)) }
        onMoved?.invoke(to!!, Json.s(creds, "device_id"), Json.s(creds, "secret"), movedHubId)
        return ok("ok" to true)
    }

    /** New hub side of "Move hub here": [private] is the decrypted devices-and-secrets part. Devices keep their keys. */
    @Synchronized fun importFrom(exportJson: String, private: Map<*, *>): Boolean {
        val m = Json.parseObj(exportJson) ?: return false
        val tmp = HashMap<String, Record>(); records.forEach { (k, v) -> tmp[k] = v.first }
        for (r in Merge.apply(tmp, Json.recordsFrom(m["records"]))) records[r.key] = r to ++seq
        (private["devices"] as? List<*>)?.filterIsInstance<Map<*, *>>()?.forEach { d ->
            val id = Json.s(d, "id") ?: return@forEach
            val key = Json.s(d, "key") ?: return@forEach
            if (id !in devices) devices[id] = Device(id, clean(Json.s(d, "name")).ifBlank { "Device" }, Hsc1.encrypt(secretKey, key.toByteArray()),
                if (Json.s(d, "role") == "admin") "admin" else "device", 0)
        }
        (private["secrets"] as? Map<*, *>)?.let { writeSecrets(mergeSecrets(readSecrets(), it)) }
        replaces = Json.s(m, "hub_id")
        save()
        return true
    }

    /** Logins: union by id (ours wins on a clash). Keys: ours if set, else theirs. */
    fun mergeSecrets(ours: Map<*, *>, theirs: Map<*, *>): String {
        val logins = LinkedHashMap<String, Any?>()
        ((theirs["logins"] as? List<*>).orEmpty() + (ours["logins"] as? List<*>).orEmpty()).filterIsInstance<Map<*, *>>().forEach { l -> Json.s(l, "id")?.let { logins[it] = l } }
        fun pick(k: String) = (ours[k] as? Map<*, *>)?.takeIf { it.isNotEmpty() } ?: theirs[k]
        return Json.obj("logins" to logins.values.toList(), "opensubtitles" to pick("opensubtitles"), "tmdb" to pick("tmdb"))
    }

    /** Credentials for a device the hub creates itself (this device, or an old hub joining as a normal device). */
    @Synchronized fun mintDevice(name: String, role: String = "device", wantId: String? = null): Pair<String, String> = mint(name, role, wantId)

    // ---------------------------------------------------------------- the household PIN (hub TV only, 1.38)

    @Synchronized fun pinSet(): Boolean = adminPin != null

    /** The hub TV's Settings makes the first PIN (physical presence at the hub). Null when done, else an error code. */
    @Synchronized fun createPinHere(pin: String): String? {
        if (adminPin != null) return "pin_exists"
        if (!PIN_RE.matches(pin)) return "bad_pin"
        val salt = ByteArray(16).also { random.nextBytes(it) }
        adminPin = Hsc1.encrypt(secretKey, Json.obj("salt" to HubSig.hex(salt), "hash" to pinHash(pin, salt)).toByteArray())
        save()
        return null
    }

    /** Checks [pin] against the stored PIN in constant time. False when none is set. */
    @Synchronized fun pinMatches(pin: String?): Boolean {
        if (pin == null || !PIN_RE.matches(pin)) return false
        val rec = adminPin?.let { Hsc1.decrypt(secretKey, it) }?.let { Json.parseObj(String(it)) } ?: return false
        val salt = Json.s(rec, "salt")?.let { h -> runCatching { ByteArray(h.length / 2) { h.substring(it * 2, it * 2 + 2).toInt(16).toByte() } }.getOrNull() } ?: return false
        return HubSig.eq(pinHash(pin, salt), Json.s(rec, "hash"))
    }

    /** The hub TV clears a forgotten PIN (the built-in hub's `catseye_hub.py pin-reset`; whoever is at it holds the hub). */
    @Synchronized fun resetPinHere() { if (adminPin != null) { adminPin = null; save() } }

    // ---------------------------------------------------------------- persistence

    @Synchronized fun stateJson(): String = Json.obj(
        "v" to 2, "hub_id" to hubId, "name" to name, "seq" to seq, "moved_to" to movedTo, "moved_hub_id" to movedHubId, "replaces" to replaces,
        "records" to Json.Raw(records.values.joinToString(",", "[", "]") { Json.obj("r" to Json.Raw(Json.recordToJson(it.first)), "s" to it.second) }),
        "devices" to devices.values.map { mapOf("id" to it.id, "name" to it.name, "key_enc" to it.keyEnc, "role" to it.role, "last_seen" to it.lastSeen, "cursor" to it.cursor) },
        "invites" to invites.map { mapOf("device_name" to it.deviceName, "expires" to it.expires, "used" to it.used) },
        "secrets" to secrets, "identity" to identJson(), "admin_pin" to adminPin,
        "future_nonces" to clock().let { now -> futureNonces.filterValues { it >= now }.map { mapOf("k" to it.key, "u" to it.value) } },
    )

    @Synchronized fun loadState(json: String) {
        val m = Json.parseObj(json) ?: return
        name = Json.s(m, "name") ?: name
        seq = Json.l(m, "seq") ?: 0
        movedTo = Json.s(m, "moved_to"); movedHubId = Json.s(m, "moved_hub_id"); replaces = Json.s(m, "replaces")
        records.clear()
        (m["records"] as? List<*>)?.filterIsInstance<Map<*, *>>()?.forEach { e ->
            val r = (e["r"] as? Map<*, *>)?.let(Json::recordFrom) ?: return@forEach
            records[r.key] = r to (Json.l(e, "s") ?: 0)
        }
        devices.clear()
        (m["devices"] as? List<*>)?.filterIsInstance<Map<*, *>>()?.forEach { d ->
            val id = Json.s(d, "id") ?: return@forEach
            // v1 state kept only bearer-token hashes; those devices pair again.
            val keyEnc = Json.s(d, "key_enc") ?: return@forEach
            devices[id] = Device(id, Json.s(d, "name") ?: "Device", keyEnc, Json.s(d, "role") ?: "device", Json.l(d, "last_seen") ?: 0, Json.l(d, "cursor") ?: 0)
        }
        invites.clear()
        (m["invites"] as? List<*>)?.filterIsInstance<Map<*, *>>()?.forEach { i ->
            invites += Invite(Json.s(i, "device_name") ?: return@forEach, Json.l(i, "expires") ?: 0, i["used"] == true)
        }
        secrets = Json.s(m, "secrets")
        adminPin = Json.s(m, "admin_pin")
        val now = clock()
        (m["future_nonces"] as? List<*>)?.filterIsInstance<Map<*, *>>()?.forEach { e ->
            val k = Json.s(e, "k") ?: return@forEach; val u = Json.l(e, "u") ?: return@forEach
            if (u < now || '|' !in k) return@forEach
            futureNonces[k] = u
            nonces.getOrPut(k.substringBefore('|')) { HashMap() }[k.substringAfter('|')] = u
        }
        Json.s(m, "identity")?.let { Hsc1.decrypt(secretKey, it) }?.let { Json.parseObj(String(it)) }?.let { i ->
            runCatching { Ident(PairingV3.loadPrivate(Json.s(i, "sign")!!), PairingV3.loadPrivate(Json.s(i, "box")!!), Json.s(i, "sign_pub")!!, Json.s(i, "box_pub")!!) }
                .getOrNull()?.let { ident = it }
        } ?: save() // a hub from before v3 keeps the identity it just made
    }

    private fun save() = persist { stateJson() }
}
