package me.proctor.shieldplayer.sync

import java.io.IOException

/** How a device reaches a hub. The app uses HTTP; tests call a HubCore directly. Throws IOException when offline. */
fun interface HubTransport {
    fun call(method: String, path: String, body: String, token: String?): HubResponse
}

class HubMoved(val url: String, val hubId: String?) : Exception("Hub moved")
class HubRefused(val status: Int, val code: String?, val body: String) : Exception("Hub said $status")

/** The device side of the protocol. */
class SyncClient(private val store: RecordStore, private val transport: HubTransport, var token: String?, private val clock: () -> Long = System::currentTimeMillis) {

    private fun call(method: String, path: String, body: String): Map<*, *> {
        val r = transport.call(method, path, body, token)
        val m = Json.parseObj(r.json) ?: emptyMap<String, Any>()
        if (r.status == 409 && Json.s(m, "error") == "moved") throw HubMoved(Json.s(m, "moved_to") ?: "", Json.s(m, "hub_id"))
        if (r.status !in 200..299) throw HubRefused(r.status, Json.s(m, "error"), r.json)
        return m
    }

    /** Push what changed here, pull what changed elsewhere. Safe to call any time; offline just throws IOException. */
    fun sync(): Int {
        val sent = store.dirtyRecords()
        val body = Json.obj("device_id" to store.deviceId, "now" to clock(), "cursor" to store.cursor,
            "changes" to Json.Raw(sent.joinToString(",", "[", "]") { Json.recordToJson(it) }))
        val m = call("POST", "/v1/sync", body)
        val back = Json.recordsFrom(m["changes"])
        val sentByKey = sent.associateBy { it.key }
        // The hub's copy of what we sent is authoritative (it may have corrected our clock).
        val adopt = back.filter { r -> sentByKey[r.key]?.let { s -> store.get(r.key) == s && s.value == r.value } == true }
        store.adopt(adopt)
        val changed = store.merge(back - adopt.toSet())
        store.pushed(sent, Json.l(m, "cursor") ?: store.cursor)
        return changed.size
    }

    fun hello(): Map<*, *> = call("GET", "/v1/hello", "")

    fun pair(code: String, deviceName: String, role: String = "device"): Map<*, *> {
        val m = call("POST", "/v1/pair", Json.obj("code" to code, "device_name" to deviceName, "device_id" to store.deviceId, "role" to role))
        token = Json.s(m, "token")
        return m
    }

    /** Everything on the hub, without changing local data (used to plan the profile merge before joining). */
    fun peek(): List<Record> {
        val m = call("POST", "/v1/sync", Json.obj("device_id" to store.deviceId, "now" to clock(), "cursor" to 0, "changes" to emptyList<Any>()))
        return Json.recordsFrom(m["changes"])
    }

    /**
     * Joining a hub with local data: profiles are matched by name ([decide] answers the ambiguous ones, or returns
     * null to ask later, in which case nothing is merged yet), then local data seeds the hub and hub data comes down.
     * Lists end up as unions; history and resume are last-writer-wins. Nothing is dropped.
     */
    fun join(decide: (ProfileMerge.Plan) -> Map<String, String>?): ProfileMerge.Plan? {
        val remote = peek()
        val plan = ProfileMerge.plan(ProfileMerge.profilesIn(store.all()), ProfileMerge.profilesIn(remote))
        val extra = if (plan.ambiguous.isNotEmpty()) decide(plan) ?: return plan else emptyMap()
        // A choice of "new" keeps the profile separate.
        ProfileMerge.applyMapping(store, plan.mapping + extra.filterValues { it != "new" })
        store.merge(remote)
        store.markAllDirty()
        sync()
        return null
    }

    fun secrets(): Map<*, *> = call("GET", "/v1/secrets", "")
    fun putSecrets(json: String) { call("PUT", "/v1/secrets", json) }

    sealed interface LeaseResult {
        data class Got(val leaseId: String, val loginId: String) : LeaseResult
        data class Busy(val holders: List<String>) : LeaseResult
        data object NoLogins : LeaseResult
    }

    fun lease(purpose: String, exclude: List<String> = emptyList()): LeaseResult = try {
        val m = call("POST", "/v1/lease", Json.obj("purpose" to purpose, "exclude" to exclude))
        LeaseResult.Got(Json.s(m, "lease_id")!!, Json.s(m, "login_id")!!)
    } catch (e: HubRefused) {
        when (e.status) {
            409 -> LeaseResult.Busy((Json.parseObj(e.body)?.get("holders") as? List<*>)?.mapNotNull { Json.s(it as? Map<*, *>, "device") }.orEmpty())
            404 -> LeaseResult.NoLogins
            else -> throw e
        }
    }

    fun heartbeat(leaseId: String): Boolean = try { call("POST", "/v1/lease/heartbeat", Json.obj("lease_id" to leaseId)); true } catch (e: HubRefused) { false }
    fun release(leaseId: String) { runCatching { call("POST", "/v1/lease/release", Json.obj("lease_id" to leaseId)) } }

    companion object {
        /**
         * "Move hub here": [newHub] pairs with the old hub as a hub, copies everything, tells the old hub where it
         * went (handing it a device token so it can carry on as a normal device). Returns the old hub's id.
         */
        fun moveHub(newHub: HubCore, old: HubTransport, code: String, newUrl: String): String {
            val pairResp = Json.parseObj(old.call("POST", "/v1/pair", Json.obj("code" to code, "device_name" to newHub.name, "role" to "hub"), null).json)
            val token = Json.s(pairResp, "token") ?: throw HubRefused(403, Json.s(pairResp, "error"), "")
            val exp = old.call("GET", "/v1/admin/export", "", token)
            if (exp.status != 200 || !newHub.importFrom(exp.json, token)) throw HubRefused(exp.status, null, exp.json)
            val (_, oldHubToken) = newHub.mintDevice(Json.s(pairResp, "name") ?: "Old hub")
            old.call("POST", "/v1/admin/moved", Json.obj("moved_to" to newUrl, "hub_id" to newHub.hubId, "device_token" to oldHubToken), token)
            return Json.s(pairResp, "hub_id") ?: ""
        }
    }
}

/** Export and import: profiles, lists, history, resume and teams; logins only if asked, under a passphrase. */
object Backup {
    private val PREFIXES = listOf("profile/", "p/", "cfg/")

    fun export(store: RecordStore, logins: String? = null, passphrase: String? = null, now: Long = System.currentTimeMillis()): String {
        val recs = store.all().filter { r -> PREFIXES.any { r.key.startsWith(it) } }
        val pairs = arrayListOf<Pair<String, Any?>>("format" to "catseye-backup", "version" to 1, "exported_at" to now,
            "records" to Json.Raw(recs.joinToString(",", "[", "]") { Json.recordToJson(it) }))
        if (logins != null) {
            require(!passphrase.isNullOrEmpty()) { "A passphrase is needed to include logins" }
            pairs += "logins" to Passphrase.encrypt(passphrase, logins.toByteArray())
        }
        return Json.obj(pairs)
    }

    data class Contents(val records: List<Record>, val logins: String?, val hasLogins: Boolean)

    /** Reads a backup. Logins come back only with the right passphrase; a wrong one fails rather than guessing. */
    fun read(json: String, passphrase: String? = null): Contents {
        val m = Json.parseObj(json) ?: throw IOException("Not a Cats Eye backup")
        if (Json.s(m, "format") != "catseye-backup") throw IOException("Not a Cats Eye backup")
        val enc = m["logins"] as? Map<*, *>
        val logins = if (enc != null && !passphrase.isNullOrEmpty()) (Passphrase.decrypt(passphrase, enc) ?: throw IOException("Wrong passphrase")).let { String(it) } else null
        return Contents(Json.recordsFrom(m["records"]).filter { r -> PREFIXES.any { r.key.startsWith(it) } }, logins, enc != null)
    }

    /** Import merges with the same rules as joining a hub: profiles by name, lists as unions, last writer wins. */
    fun importInto(store: RecordStore, c: Contents, decide: (ProfileMerge.Plan) -> Map<String, String>?): ProfileMerge.Plan? {
        // Here the backup is "local" to the plan: its profiles map onto this device's profiles.
        val plan = ProfileMerge.plan(ProfileMerge.profilesIn(c.records), ProfileMerge.profilesIn(store.all()))
        val extra = if (plan.ambiguous.isNotEmpty()) decide(plan) ?: return plan else emptyMap()
        val mapping = plan.mapping + extra.filterValues { it != "new" }
        val renamed = c.records.mapNotNull { r ->
            var k = r.key
            for ((from, to) in mapping) {
                if (k == "profile/$from") return@mapNotNull null
                if (k.startsWith("p/$from/")) k = "p/$to/" + k.removePrefix("p/$from/")
            }
            r.copy(key = k)
        }
        store.merge(renamed, markDirty = true)
        return null
    }
}
