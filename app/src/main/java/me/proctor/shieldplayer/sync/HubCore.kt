package me.proctor.shieldplayer.sync

import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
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
}

data class HubResponse(val status: Int, val json: String)

/**
 * The hub, independent of where it runs (inside the app, or mirrored line for line by hub/catseye_hub.py).
 * Protocol: docs/hub-protocol.md. State is saved through [persist]; the secrets key comes from [secretKey]
 * and is stored apart from the state. Nothing here logs.
 */
class HubCore(
    val hubId: String,
    var name: String,
    private val secretKey: ByteArray,
    private val clock: () -> Long = System::currentTimeMillis,
    private val random: SecureRandom = SecureRandom(),
    private val persist: (String) -> Unit = {},
) {
    data class Device(val id: String, val name: String, val tokenHash: String, val role: String, var lastSeen: Long)
    data class Lease(val id: String, val loginId: String, val deviceId: String, val deviceName: String, var expires: Long, val purpose: String)

    private val records = LinkedHashMap<String, Pair<Record, Long>>()
    private var seq = 0L
    private val devices = LinkedHashMap<String, Device>()
    private var secrets: String? = null // hsc1 ciphertext of {"logins":[...],"opensubtitles":{...}}
    val leases = LinkedHashMap<String, Lease>()
    var movedTo: String? = null; private set
    var movedHubId: String? = null; private set
    var replaces: String? = null; private set

    var code: String = newCode(); private set
    private var codeExpires = clock() + CODE_TTL
    private val attempts = HashMap<String, ArrayDeque<Long>>()
    private var wrongTotal = 0

    /** Called when another hub took over (in-app hub: become a normal device with this token). */
    var onMoved: ((url: String, token: String?) -> Unit)? = null

    companion object {
        const val VERSION = 1
        const val CODE_TTL = 10 * 60_000L
        const val LEASE_TTL = 45_000L
        const val PAIR_PER_MINUTE = 5
        const val WRONG_BEFORE_ROTATE = 10
    }

    private fun newCode() = (0 until 6).joinToString("") { random.nextInt(10).toString() }
    private fun newId(n: Int = 16) = ByteArray(n).also { random.nextBytes(it) }.joinToString("") { "%02x".format(it) }

    /** The code to show on the hub's screen (rotates every 10 minutes and after each pairing). */
    @Synchronized fun currentCode(): String { if (clock() > codeExpires) rotate(); return code }
    private fun rotate() { code = newCode(); codeExpires = clock() + CODE_TTL; wrongTotal = 0 }

    @Synchronized fun recordCount() = records.values.count { !it.first.deleted }
    @Synchronized fun allRecords(): List<Record> = records.values.map { it.first }
    @Synchronized fun deviceList(): List<Device> = devices.values.toList()

    // ---------------------------------------------------------------- secrets

    @Synchronized fun readSecrets(): Map<*, *> = secrets?.let { Hsc1.decrypt(secretKey, it) }?.let { Json.parseObj(String(it)) } ?: emptyMap<String, Any>()
    @Synchronized fun writeSecrets(json: String) { secrets = Hsc1.encrypt(secretKey, json.toByteArray()); save() }
    fun logins(): List<Map<*, *>> = (readSecrets()["logins"] as? List<*>)?.filterIsInstance<Map<*, *>>().orEmpty()

    // ---------------------------------------------------------------- requests

    private fun err(status: Int, code: String, vararg extra: Pair<String, Any?>) = HubResponse(status, Json.obj(listOf("error" to code) + extra))
    private fun ok(vararg pairs: Pair<String, Any?>) = HubResponse(200, Json.obj(*pairs))

    private fun auth(header: String?): Device? {
        val token = header?.removePrefix("Bearer ")?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val h = Hsc1.sha256Hex(token)
        return devices.values.firstOrNull { java.security.MessageDigest.isEqual(it.tokenHash.toByteArray(), h.toByteArray()) }?.also { it.lastSeen = clock() }
    }

    @Synchronized
    fun handle(method: String, path: String, authHeader: String?, body: String, source: InetAddress): HubResponse {
        if (!HubNet.allowed(source)) return err(403, "not_allowed")
        val p = path.substringBefore('?').trimEnd('/')
        if (method == "GET" && p == "/v1/hello") return ok(
            "service" to "catseye-hub", "version" to VERSION, "hub_id" to hubId, "name" to name,
            "devices" to devices.size, "moved_to" to movedTo, "replaces" to replaces,
        )
        if (method == "POST" && p == "/v1/pair") return pair(body, source)
        if (movedTo != null && p != "/v1/admin/export") return err(409, "moved", "moved_to" to movedTo, "hub_id" to movedHubId)
        val dev = auth(authHeader) ?: return err(401, "unauthorized")
        val m = Json.parseObj(body) ?: emptyMap<String, Any>()
        return when {
            method == "POST" && p == "/v1/sync" -> sync(dev, m)
            method == "GET" && p == "/v1/secrets" -> HubResponse(200, Json.obj(readSecrets().entries.map { it.key.toString() to it.value }))
            method == "PUT" && p == "/v1/secrets" -> { writeSecrets(body); ok("ok" to true) }
            method == "POST" && p == "/v1/lease" -> lease(dev, m)
            method == "POST" && p == "/v1/lease/heartbeat" -> heartbeat(dev, m)
            method == "POST" && p == "/v1/lease/release" -> { leases.remove(Json.s(m, "lease_id")); save(); ok("ok" to true) }
            method == "GET" && p == "/v1/devices" -> ok("devices" to devices.values.map { mapOf("id" to it.id, "name" to it.name, "role" to it.role, "last_seen" to it.lastSeen) })
            method == "GET" && p == "/v1/admin/export" -> if (dev.role != "hub") err(403, "hub_role_needed") else export(authHeader!!.removePrefix("Bearer ").trim())
            method == "POST" && p == "/v1/admin/moved" -> if (dev.role != "hub") err(403, "hub_role_needed") else moved(m)
            else -> err(404, "not_found")
        }
    }

    private fun pair(body: String, source: InetAddress): HubResponse {
        val ip = source.hostAddress ?: "?"
        val now = clock()
        val q = attempts.getOrPut(ip) { ArrayDeque() }
        while (q.isNotEmpty() && now - q.first() > 60_000) q.removeFirst()
        if (q.size >= PAIR_PER_MINUTE) return err(429, "too_many_attempts")
        q.addLast(now)
        val m = Json.parseObj(body) ?: return err(400, "bad_request")
        if (now > codeExpires) rotate()
        val given = Json.s(m, "code").orEmpty()
        if (!java.security.MessageDigest.isEqual(given.toByteArray(), code.toByteArray())) {
            if (++wrongTotal >= WRONG_BEFORE_ROTATE) rotate()
            return err(403, "wrong_code")
        }
        val role = if (Json.s(m, "role") == "hub") "hub" else "device"
        val id = Json.s(m, "device_id")?.takeIf { it.matches(Regex("[A-Za-z0-9_-]{8,64}")) } ?: newId(8)
        val token = newId(32)
        devices[id] = Device(id, Json.s(m, "device_name")?.take(40)?.ifBlank { null } ?: "Device", Hsc1.sha256Hex(token), role, now)
        rotate()
        save()
        return ok("token" to token, "device_id" to id, "hub_id" to hubId, "name" to name)
    }

    private fun sync(dev: Device, m: Map<*, *>): HubResponse {
        val now = clock()
        val deviceNow = Json.l(m, "now") ?: now
        val incoming = Json.recordsFrom(m["changes"]).map { Merge.correctSkew(it, deviceNow, now) }
        val tmp = HashMap<String, Record>(); records.forEach { (k, v) -> tmp[k] = v.first }
        for (r in Merge.apply(tmp, incoming)) records[r.key] = r to ++seq
        val cursor = Json.l(m, "cursor") ?: 0
        val sentKeys = incoming.map { it.key }.toSet()
        // Everything newer than the device's cursor, plus the hub's version of whatever it just sent (authoritative timestamps).
        val out = records.values.filter { it.second > cursor || it.first.key in sentKeys }.map { it.first }
        save()
        return HubResponse(200, Json.obj("now" to now, "cursor" to seq, "changes" to Json.Raw(out.joinToString(",", "[", "]") { Json.recordToJson(it) })))
    }

    private fun expireLeases() { val now = clock(); leases.values.removeAll { it.expires < now } }

    private fun lease(dev: Device, m: Map<*, *>): HubResponse {
        expireLeases()
        val logins = logins()
        if (logins.isEmpty()) return err(404, "no_logins")
        val exclude = (m["exclude"] as? List<*>)?.mapNotNull { it as? String }.orEmpty().toSet()
        val held = leases.values.map { it.loginId }.toSet()
        val free = logins.firstOrNull { val id = Json.s(it, "id"); id != null && id !in held && id !in exclude }
            ?: return err(409, "busy", "holders" to leases.values.map { mapOf("device" to it.deviceName, "login_id" to it.loginId, "purpose" to it.purpose) })
        val l = Lease(newId(12), Json.s(free, "id")!!, dev.id, dev.name, clock() + LEASE_TTL, Json.s(m, "purpose") ?: "play")
        leases[l.id] = l
        save()
        return ok("lease_id" to l.id, "login_id" to l.loginId, "ttl" to LEASE_TTL / 1000)
    }

    private fun heartbeat(dev: Device, m: Map<*, *>): HubResponse {
        expireLeases()
        val l = leases[Json.s(m, "lease_id")]?.takeIf { it.deviceId == dev.id } ?: return err(410, "lease_gone")
        l.expires = clock() + LEASE_TTL
        return ok("ok" to true, "ttl" to LEASE_TTL / 1000)
    }

    /** Everything a new hub needs. Secrets travel encrypted with a key derived from the new hub's token. */
    private fun export(token: String): HubResponse {
        val secretsPlain = Json.obj(readSecrets().entries.map { it.key.toString() to it.value })
        return HubResponse(200, Json.obj(
            "hub_id" to hubId, "name" to name,
            "records" to Json.Raw(records.values.joinToString(",", "[", "]") { Json.recordToJson(it.first) }),
            "devices" to devices.values.filter { it.role != "hub" }.map { mapOf("id" to it.id, "name" to it.name, "token_hash" to it.tokenHash, "role" to it.role) },
            "secrets" to Hsc1.encrypt(Hsc1.transferKey(token), secretsPlain.toByteArray()),
        ))
    }

    private fun moved(m: Map<*, *>): HubResponse {
        movedTo = Json.s(m, "moved_to"); movedHubId = Json.s(m, "hub_id")
        leases.clear()
        save()
        onMoved?.invoke(movedTo ?: "", Json.s(m, "device_token"))
        return ok("ok" to true)
    }

    /**
     * New hub side of "Move hub here": merge the old hub's export. Records merge last-writer-wins (nothing dropped),
     * device tokens keep working (their hashes come along), and logins are re-encrypted with this hub's key.
     */
    @Synchronized fun importFrom(exportJson: String, tokenUsed: String): Boolean {
        val m = Json.parseObj(exportJson) ?: return false
        val tmp = HashMap<String, Record>(); records.forEach { (k, v) -> tmp[k] = v.first }
        for (r in Merge.apply(tmp, Json.recordsFrom(m["records"]))) records[r.key] = r to ++seq
        (m["devices"] as? List<*>)?.filterIsInstance<Map<*, *>>()?.forEach { d ->
            val id = Json.s(d, "id") ?: return@forEach
            if (id !in devices) devices[id] = Device(id, Json.s(d, "name") ?: "Device", Json.s(d, "token_hash") ?: return@forEach, Json.s(d, "role") ?: "device", 0)
        }
        val theirs = Json.s(m, "secrets")?.let { Hsc1.decrypt(Hsc1.transferKey(tokenUsed), it) }?.let { Json.parseObj(String(it)) }
        if (theirs != null) writeSecrets(mergeSecrets(readSecrets(), theirs))
        replaces = Json.s(m, "hub_id")
        save()
        return true
    }

    /** Logins: union by id (ours wins on a clash). OpenSubtitles: ours if set, else theirs. */
    fun mergeSecrets(ours: Map<*, *>, theirs: Map<*, *>): String {
        val logins = LinkedHashMap<String, Any?>()
        ((theirs["logins"] as? List<*>).orEmpty() + (ours["logins"] as? List<*>).orEmpty()).filterIsInstance<Map<*, *>>().forEach { l -> Json.s(l, "id")?.let { logins[it] = l } }
        val os = (ours["opensubtitles"] as? Map<*, *>)?.takeIf { it.isNotEmpty() } ?: theirs["opensubtitles"]
        return Json.obj("logins" to logins.values.toList(), "opensubtitles" to os)
    }

    /** A token for a device the hub creates itself (the old hub, so it can join the new one as a normal device). */
    @Synchronized fun mintDevice(name: String, role: String = "device"): Pair<String, String> {
        val id = newId(8); val token = newId(32)
        devices[id] = Device(id, name, Hsc1.sha256Hex(token), role, clock())
        save()
        return id to token
    }

    // ---------------------------------------------------------------- persistence

    @Synchronized fun stateJson(): String = Json.obj(
        "hub_id" to hubId, "name" to name, "seq" to seq, "moved_to" to movedTo, "moved_hub_id" to movedHubId, "replaces" to replaces,
        "records" to Json.Raw(records.values.joinToString(",", "[", "]") { Json.obj("r" to Json.Raw(Json.recordToJson(it.first)), "s" to it.second) }),
        "devices" to devices.values.map { mapOf("id" to it.id, "name" to it.name, "token_hash" to it.tokenHash, "role" to it.role, "last_seen" to it.lastSeen) },
        "secrets" to secrets,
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
            devices[id] = Device(id, Json.s(d, "name") ?: "Device", Json.s(d, "token_hash") ?: return@forEach, Json.s(d, "role") ?: "device", Json.l(d, "last_seen") ?: 0)
        }
        secrets = Json.s(m, "secrets")
    }

    private fun save() = persist(stateJson())
}
