package me.proctor.shieldplayer.sync

import me.proctor.shieldplayer.cloud.CloudMerge
import java.io.IOException
import java.security.SecureRandom

/** How a device reaches a hub. The app uses HTTP; tests call a HubCore directly. Throws IOException when offline. */
fun interface HubTransport {
    fun call(method: String, path: String, body: String, headers: Map<String, String>): HubResponse
}

class HubMoved(val url: String, val hubId: String?) : Exception("Hub moved")
/** [signed]: the answer carried the hub's valid signature (only then can it revoke a lease). */
class HubRefused(val status: Int, val code: String?, val body: String, val signed: Boolean = false) : Exception("Hub said $status")
/** The address answered, but not as our hub (no valid signature). Treated like "offline": nothing more is sent there. */
class HubUntrusted(msg: String = "That address didn't prove it's your hub") : IOException(msg)

/** What a device keeps after pairing. [secret] never leaves the device again; requests are signed with a key derived from it. */
data class DeviceCreds(val deviceId: String, val secret: String, val hubId: String, val signPub: String? = null, val boxPub: String? = null) {
    val key: ByteArray get() = HubSig.deviceKey(secret)
    /** The hub key pinned at pairing (v3). Null for a pairing from before v3: such a TV pairs again. */
    val pin: PairingV3.Pin? get() = if (signPub != null && boxPub != null) PairingV3.Pin(signPub, boxPub) else null
}

data class PairInfo(val creds: DeviceCreds, val hubName: String?, val role: String?)
data class LoginLabel(val id: String, val label: String, val host: String?)

/** The device side of protocol v2 (docs/hub-protocol.md). */
class SyncClient(
    private val store: RecordStore,
    private val transport: HubTransport,
    var creds: DeviceCreds?,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    interface Contact {
        fun needsProof(): Boolean
        /** An answer signed with this TV's key came back. */
        fun proved()
        /** Nothing came back, or not from our hub. */
        fun lost()
        /** An unsigned "no" in the hub's words ([code]): this TV isn't paired with it, the time is off, and so on. False: it's another
         *  household's hub that says it, at the address ours had. */
        fun refused(code: String?): Boolean
    }

    /** 1.50: hears how each signed request went, and says when the hub must prove itself first ([HubContact]). */
    var contact: Contact? = null

    /**
     * 1.51: Google Drive's engine beside a hub sync (docs/design/spec.md, "Google Drive"). [took] is how long an answer took,
     * in ms. None of these ever waits for Google. Null with Drive off, and then nothing in this class is any different.
     */
    interface Cloud {
        /** Whether the hub is asked for what it has before [waiting] goes to it: an ordinary sync with nothing in it. */
        fun askFirst(waiting: List<Record>): Boolean
        /** A good answer to a sync that carried nothing, before it's taken in. */
        fun answered(hubNow: Long, took: Long)
        /** Every good answer, after it's taken in. [asked]: it was the [askFirst] one. True: the clock is right now, and [offset] would put it right twice. */
        fun synced(hubNow: Long, took: Long, sent: List<Record>, back: List<Record>, asked: Boolean): Boolean
        /** Before a join does anything at all. Waits for whatever Drive is doing on this TV, never for Google. */
        fun joinStarts()
        fun beforeRename(moved: Map<String, String>)
        fun afterRename(remote: List<Record>)
        /** However the join ended; more than once is fine. */
        fun joinEnds()
    }
    var cloud: Cloud? = null

    private val random = SecureRandom()
    /** Hub time minus ours, learned from a "bad_time" answer. Only ever used for signing timestamps. */
    var offset = 0L

    class Signed(val m: Map<*, *>, val nonce: String, val key: ByteArray) {
        fun decrypt(token: String?): Map<*, *>? = token?.let { Hsc1.decrypt(HubSig.payloadKey(key, nonce), it) }?.let { Json.parseObj(String(it)) }
    }

    /** A signed request; the answer must carry the hub's signature or it's thrown away ([HubUntrusted]). */
    fun signed(method: String, path: String, body: (nonce: String) -> String = { "" }): Signed {
        val w = contact ?: return ask(method, path, body)
        if (method != "GET" && path !in HubContact.ID_ONLY && w.needsProof()) prove()
        return try { ask(method, path, body).also { w.proved() } }
            catch (e: HubRefused) {
                if (e.signed) w.proved() else if (e.status == 413) w.lost() else if (!w.refused(e.code)) { w.lost(); throw HubUntrusted(OTHER_HUB) }
                throw e
            }
            catch (e: HubMoved) { w.lost(); throw e }
            catch (e: IOException) { w.lost(); throw e }
    }

    private fun ask(method: String, path: String, body: (nonce: String) -> String, retried: Boolean = false): Signed {
        val c = creds ?: throw HubRefused(401, "not_paired", "")
        val nonce = HubSig.nonce(random)
        val text = if (method == "GET") "" else body(nonce)
        val bytes = text.toByteArray(Charsets.UTF_8)
        val ts = (clock() + offset).toString()
        val key = c.key
        val r = transport.call(method, path, text, mapOf("X-CE-Device" to c.deviceId, "X-CE-Ts" to ts, "X-CE-Nonce" to nonce,
            "X-CE-Sig" to HubSig.requestSig(key, method, path, ts, nonce, bytes)))
        val m = Json.parseObj(r.json) ?: emptyMap<String, Any>()
        if ((r.status == 401 || r.status == 429) && r.sig == null) {
            // Refusals aren't signed; the only thing taken from one is a clock hint, and only once.
            if (Json.s(m, "error") == "bad_time" && !retried) { Json.l(m, "now")?.let { offset = it - clock() }; return ask(method, path, body, true) }
            // 1.50: a 401 without the hub's own words is somebody else's (a hotel's router, say): not our hub saying no.
            throw HubRefused(401, Json.s(m, "error") ?: throw HubUntrusted(), "")
        }
        // 1.50: too big is refused before the hub knows who's asking, so it isn't signed. Not a stranger, just a no.
        if (r.status == 413 && r.sig == null) throw HubRefused(413, "too_large", "")
        if (!HubSig.eq(r.sig, HubSig.responseSig(key, nonce, r.status, r.json.toByteArray(Charsets.UTF_8)))) throw HubUntrusted()
        if (r.status == 409 && Json.s(m, "error") == "moved") {
            val to = Json.s(m, "moved_to")
            // A signed forwarding note from our own hub, and only ever to a home-network address.
            if (!HubNet.privateUrl(to)) throw HubRefused(409, "moved_bad_address", "")
            throw HubMoved(to!!, Json.s(m, "hub_id"))
        }
        if (r.status !in 200..299) throw HubRefused(r.status, Json.s(m, "error"), r.json, signed = true)
        return Signed(m, nonce, key)
    }

    private fun call(method: String, path: String, body: String = ""): Map<*, *> = signed(method, path, { body }).m

    private fun plain(method: String, path: String, body: String = ""): Pair<Int, Map<*, *>> {
        val r = transport.call(method, path, body, emptyMap())
        return r.status to (Json.parseObj(r.json) ?: emptyMap<String, Any>())
    }

    /** Proves the hub at this address holds our key. Returns its hub id (a new id after a move, when the new hub's
     *  identity keys, carried in this signed answer, become the pin). */
    fun prove(): String {
        val m = call("GET", "/v1/prove")
        val id = Json.s(m, "hub_id") ?: throw HubUntrusted()
        val c = creds
        val sign = Json.s(m, "sign_pub"); val box = Json.s(m, "box_pub")
        if (c != null && sign != null && box != null && PairingV3.loadPublic(sign) != null && PairingV3.loadPublic(box) != null &&
            (c.pin == null || id != c.hubId)) creds = c.copy(signPub = sign, boxPub = box)
        return id
    }

    /**
     * Push what changed here, pull what changed elsewhere. Safe to call any time; offline just throws IOException.
     * The cursor belongs to one hub: a different hub id means a full merge (nothing skipped after a move).
     *
     * 1.50: at most [SLICE_BYTES] of changes in one request, and as many requests as that takes. A hub refuses a body over 256 KB, so a TV with
     * long lists that joined a hub sent the same refused request for good. What a request carried is settled before the
     * next one goes, so a cut-off one loses nothing.
     */
    fun sync(): Int {
        brought = 0
        val c = cloud
        // 1.51: whether this hub has said what it has, in this sync. Looked at with the very changes that would go: one pressed a moment later isn't among them.
        var heard = c == null; var asks = 0
        val done = HashSet<String>()
        var pins = false
        while (true) {
            val hub = creds?.hubId
            // 1.51: somebody whose PIN this TV doesn't know never goes to a hub. The store doesn't offer them either: two locks on one door.
            val waiting = store.dirtyRecords().filter { it.key !in done && !CloudMerge.locked(it) }
            if (!heard && asks < 2 && c!!.askFirst(waiting)) {
                asks++; brought += syncSome(emptyList(), asked = true)
                heard = creds?.hubId == hub // or it turned out to be another hub, which has lists of its own
                continue
            }
            val sent = slice(waiting)
            brought += syncSome(sent)
            heard = c == null || creds?.hubId == hub
            if (creds?.hubId != hub) done.clear() else sent.mapTo(done) { it.key } // another hub: everything goes to it
            if (creds?.hubId == hub && sent.size >= waiting.size) {
                // 1.51: a PIN this answer would have lost ([Pins]) goes back up in one more request, once.
                val back = store.takePutBack()
                if (pins || back.isEmpty()) return brought
                pins = true; done -= back
            }
        }
    }

    /** What the last [sync] changed here, also when it was cut off after a part that did. */
    @Volatile var brought = 0; private set

    private fun size(r: Record) = Json.recordToJson(r).toByteArray(Charsets.UTF_8).size + 1

    /** The first of [waiting] that fit in one request; always at least one. */
    private fun slice(waiting: List<Record>): List<Record> {
        var bytes = 0
        val n = waiting.indexOfFirst { bytes += size(it); bytes > SLICE_BYTES }
        return if (n < 0) waiting else waiting.take(maxOf(1, n))
    }

    private fun syncSome(sent: List<Record>, asked: Boolean = false): Int {
        val c = creds ?: throw HubRefused(401, "not_paired", "")
        val body = Json.obj("now" to clock() + offset, "cursor" to store.cursorFor(c.hubId),
            // One this big is over the hub's limit for an item, which it drops without a word: left out, so it can't hold up the rest.
            "changes" to Json.Raw(sent.filter { sent.size > 1 || size(it) <= SLICE_BYTES }.joinToString(",", "[", "]") { Json.recordToJson(it) }))
        val from = System.nanoTime()
        val m = call("POST", "/v1/sync", body)
        val took = (System.nanoTime() - from) / 1_000_000
        val hub = Json.s(m, "hub_id") ?: c.hubId
        if (hub != c.hubId) {
            creds = c.copy(hubId = hub)
            store.markAllDirty(hub)
            return 0
        }
        val back = Json.recordsFrom(m["changes"]); val now = Json.l(m, "now")
        if (sent.isEmpty() && now != null) cloud?.answered(now, took)
        val n = store.applySync(hub, sent, back, Json.l(m, "cursor") ?: 0).size
        if (now != null && cloud?.synced(now, took, sent, back, asked) == true) offset = 0
        return n
    }

    fun hello(): Map<*, *> = plain("GET", "/v1/hello").second

    /** What this TV is doing, for `catseye devices` / `now-playing` (screen, title, profile, version). */
    fun status(screen: String, title: String?, profile: String?, version: String) {
        call("POST", "/v1/status", Json.obj("screen" to screen, "title" to title, "profile" to profile, "version" to version))
    }

    // ---------------------------------------------------------------- pairing

    private fun deviceId() = store.deviceId

    /**
     * Code pairing (v3): SPEKE under the code, so nothing sent here (or to a rogue) lets anyone test code guesses
     * offline. The hub signs the transcript with its identity key, which is pinned with the credentials.
     */
    fun pair(code: String, deviceName: String): PairInfo {
        val digits = code.filter { it in '0'..'9' }
        val sid = HubSig.nonce(random)
        val run = PairingV3.Run(digits, "pair", sid, random)
        val (st, m) = plain("POST", "/v1/pair/start", Json.obj("sid" to sid, "a" to run.publicHex, "device_name" to deviceName, "device_id" to deviceId()))
        if (st != 200) throw HubRefused(st, Json.s(m, "error"), "")
        val a = PairingV3.finish("pair", sid, run, m)
        val (st2, done) = plain("POST", "/v1/pair/finish", Json.obj("sid" to sid, "confirm" to a.keys.devConfirm))
        if (st2 != 200) throw HubRefused(st2, Json.s(done, "error"), "")
        return PairingV3.openDone(a, done).also { creds = it.creds }
    }

    data class InviteCheck(val hubName: String, val fingerprint: String, val invite: Boolean)

    /** Is there an invite for this TV's name? (No ids, nothing claimable: just yes or no, and the hub's fingerprint.) */
    fun invites(deviceName: String): InviteCheck {
        val (st, m) = plain("GET", "/v1/invites?name=" + java.net.URLEncoder.encode(deviceName, "UTF-8").replace("+", "%20"))
        if (st != 200) throw HubRefused(st, Json.s(m, "error"), "")
        return InviteCheck(HubCore.clean(Json.s(m, "hub_name")).ifBlank { "Home hub" }, HubCore.clean(Json.s(m, "fingerprint"), 19), m["invite"] == true)
    }

    /** The TV's half of an invite: [code] is shown on screen; the admin types it into `catseye invite approve`.
     *  The request carries only this run's public value: nothing a rogue could test code guesses against. */
    class InviteTicket(val rid: String, val code: String, internal val run: PairingV3.Run) {
        /** Confirms sent for this ticket. Each one lets whoever answered test one code guess, so a ticket gets
         *  [MAX_CONFIRMS] and is then spent: a dropped or refused confirm needs a fresh invite and code (P-M1).
         *  It lives on the ticket, so polling again after a reconnect doesn't reset it. */
        private val confirms = java.util.concurrent.atomic.AtomicInteger(0)
        val spent get() = confirms.get() >= MAX_CONFIRMS
        internal fun spend(): Boolean = confirms.incrementAndGet() <= MAX_CONFIRMS
        companion object { const val MAX_CONFIRMS = 1 }
    }

    fun requestInvite(deviceName: String): InviteTicket {
        val code = HubSig.code(random)
        val rid = HubSig.nonce(random)
        val run = PairingV3.Run(code, "invite", rid, random)
        val (st, m) = plain("POST", "/v1/invite/request", Json.obj("rid" to rid, "device_name" to deviceName, "device_id" to deviceId(), "a" to run.publicHex))
        if (st != 202) throw HubRefused(st, Json.s(m, "error"), "")
        return InviteTicket(rid, code, run)
    }

    /** Null while the admin hasn't approved yet. A hub that answers under another code fails here (403 wrong_code). */
    fun pickupInvite(t: InviteTicket): PairInfo? {
        if (t.spent) throw HubRefused(410, "invite_spent", "") // never a second answer (and a second guess) for one code
        val (st, m) = plain("POST", "/v1/invite/pickup", Json.obj("rid" to t.rid))
        if (st == 202) return null
        if (st != 200) throw HubRefused(st, Json.s(m, "error"), "")
        val a = PairingV3.finish("invite", t.rid, t.run, m)
        if (!t.spend()) throw HubRefused(410, "invite_spent", "") // counted before the confirm leaves, so a dropped one counts
        val (st2, done) = plain("POST", "/v1/invite/finish", Json.obj("rid" to t.rid, "confirm" to a.keys.devConfirm))
        if (st2 != 200) throw HubRefused(st2, Json.s(done, "error"), "")
        return PairingV3.openDone(a, done).also { creds = it.creds }
    }

    /** Everything on the hub, without changing local data (used to plan the profile merge before joining). */
    fun peek(): List<Record> = Json.recordsFrom(call("POST", "/v1/sync", Json.obj("now" to clock() + offset, "cursor" to 0, "changes" to emptyList<Any>()))["changes"])

    /** 1.51: the people this TV renamed in earlier joins (old id to new), from what it remembers ([SyncManager]). */
    var renamed: Map<String, String> = emptyMap()
    /** 1.51: told what a join is about to rename, and who was here as it began, before the store changes: an app closed in the middle still knows. */
    var onRename: ((moved: Map<String, String>, lived: Set<String>) -> Unit)? = null

    /** 1.48: the profiles the last [join] moved (local id -> household id). Set before its sync, so a join that fails after the move still says so. */
    var mapped: Map<String, String> = emptyMap(); private set

    /**
     * Joining a hub with local data: profiles are matched by name ([decide] answers the ambiguous ones, or returns
     * null to ask later, in which case nothing is merged yet), then local data seeds the hub and hub data comes down.
     * Lists end up as unions; history and resume are last-writer-wins. Nothing is dropped.
     */
    fun join(decide: (ProfileMerge.Plan) -> Map<String, String>?): ProfileMerge.Plan? {
        cloud?.joinStarts()
        val open = try { merge(decide) } finally { cloud?.joinEnds() } // before the sync, which is then an ordinary one
        if (open == null) sync()
        return open
    }

    /** The join up to its sync: null when everything is matched and merged, or the questions still open. */
    private fun merge(decide: (ProfileMerge.Plan) -> Map<String, String>?): ProfileMerge.Plan? {
        val remote = peek()
        val remoteProfiles = ProfileMerge.profilesIn(remote)
        val lived = ProfileMerge.profilesIn(store.all()).map { it.id }.toSet()
        ProfileMerge.dropRenameMarks(store, remote, renamed)
        if (remoteProfiles.isNotEmpty()) {
            // 1.38: a local profile with nothing in it (the "Me" a fresh TV makes at its first sign-in) and no household
            // match is dropped, never pushed: the household's own profiles come down instead.
            for (p in ProfileMerge.profilesIn(store.all())) {
                val matched = remoteProfiles.any { it.id == p.id || ProfileMerge.norm(it.name) == ProfileMerge.norm(p.name) }
                if (!matched && store.live("p/${p.id}/").isEmpty()) {
                    // Never reached this hub: gone with no tombstone. Known to it (a tombstone there): a tombstone here too.
                    if (remote.none { it.key == "profile/${p.id}" }) store.forget("profile/${p.id}") else store.delete("profile/${p.id}")
                }
            }
        }
        val plan = ProfileMerge.plan(ProfileMerge.profilesIn(store.all()), remoteProfiles)
        val extra = if (plan.ambiguous.isNotEmpty()) decide(plan) ?: return plan else emptyMap()
        // Every question needs an answer (a household profile, or "new" chosen on purpose); otherwise keep asking.
        if (plan.ambiguous.keys.any { it !in extra }) return plan
        // A choice of "new" keeps the profile separate.
        mapped = plan.mapping + extra.filterValues { it != "new" }
        onRename?.invoke(mapped, lived)
        cloud?.beforeRename(mapped)
        ProfileMerge.applyMapping(store, mapped, renamed)
        cloud?.afterRename(remote)
        store.merge(remote)
        store.markAllDirty(creds?.hubId)
        return null
    }

    // ---------------------------------------------------------------- logins and keys (a TV never reads the whole pool)

    fun logins(): List<LoginLabel> = (call("GET", "/v1/logins")["logins"] as? List<*>)?.filterIsInstance<Map<*, *>>()
        ?.mapNotNull { LoginLabel(Json.s(it, "id") ?: return@mapNotNull null, Json.s(it, "label") ?: "Login", Json.s(it, "host")) }.orEmpty()

    /** A signed request whose secret part ([inner], JSON) only the pinned hub can open, bound to this request. */
    fun sealed(path: String, field: String, inner: String): Signed {
        val box = creds?.pin?.boxPub ?: throw HubRefused(426, "pair_again", "")
        return signed("POST", path, { n -> Json.obj(field to PairingV3.seal(box, inner.toByteArray(), PairingV3.aad(path, n))) })
    }

    /** Shares a login with the hub, sealed to the pinned hub key (never in a plain body). It stays this TV's own
     *  until an admin approves it for the household. */
    fun addLogin(l: PoolLogin): String? {
        val box = creds?.pin?.boxPub ?: throw HubRefused(426, "pair_again", "")
        val inner = Json.obj(l.toMap().entries.map { it.key to it.value }).toByteArray()
        return Json.s(signed("POST", "/v1/logins/add", { n -> Json.obj("login_enc" to PairingV3.seal(box, inner, PairingV3.aad("/v1/logins/add", n))) }).m, "id")
    }
    fun removeLogin(id: String) { call("POST", "/v1/logins/remove", Json.obj("id" to id)) }

    /** TMDB and OpenSubtitles keys, encrypted for this device. */
    fun keys(): Map<*, *> = signed("GET", "/v1/keys").let { it.decrypt(Json.s(it.m, "keys_enc")) ?: emptyMap<String, Any>() }

    fun report(json: String) { call("POST", "/v1/reports", json) }

    // ---------------------------------------------------------------- leases

    sealed interface LeaseResult {
        /** [settleMs] (1.30, 1.35): another holder just let go of this login (a revoke handover), so the provider may count
         *  its connection for a few seconds more; recheck instead of giving the login up. */
        data class Got(val leaseId: String, val login: PoolLogin, val ttlMs: Long, val beatMs: Long = 15_000, val settleMs: Long = 0) : LeaseResult
        data class Busy(val holders: List<String>) : LeaseResult
        data object NoLogins : LeaseResult
        /** 1.17: this priority TV took a login; it may start once the hub says the old holder let go ([claim]). */
        data class Pending(val leaseId: String, val loginId: String?, val retryMs: Long, val ttlMs: Long, val beatMs: Long) : LeaseResult
        /** 1.35: this TV already holds the hub's cap of leases (2). Never a bump; its own message. */
        data object DeviceLimit : LeaseResult
    }

    private fun got(s: Signed): LeaseResult.Got {
        val login = s.decrypt(Json.s(s.m, "login_enc"))?.let { PoolLogin.from(it) } ?: throw HubUntrusted("The lease didn't decrypt")
        return LeaseResult.Got(Json.s(s.m, "lease_id")!!, login, (Json.l(s.m, "ttl") ?: 45) * 1000, beatOf(s.m), (Json.l(s.m, "settle_ms") ?: 0).coerceIn(0, LeasePolicy.MAX_SETTLE_MS))
    }

    private fun beatOf(m: Map<*, *>): Long = ((Json.l(m, "beat") ?: 15).coerceIn(1, 15)) * 1000

    /** Leases one login; its credentials come back encrypted for this device only. [loginId] asks for that login.
     *  [host] is the provider host of this TV's catalog: a 1.17 hub leases only that provider's logins. */
    /** [askId] (1.39.1 N2): the same id on a retry after a timeout gets back the lease the first ask was granted. */
    fun lease(purpose: String, exclude: List<String> = emptyList(), loginId: String? = null, host: String? = null, askId: String? = null): LeaseResult = try {
        val s = signed("POST", "/v1/lease", { Json.obj("purpose" to purpose, "exclude" to exclude, "login_id" to loginId, "host" to host, "ask_id" to askId) })
        if (s.m["pending"] == true) LeaseResult.Pending(Json.s(s.m, "lease_id") ?: throw HubUntrusted(), Json.s(s.m, "login_id"),
            (Json.l(s.m, "retry_ms") ?: 500).coerceIn(200, 5_000), (Json.l(s.m, "ttl") ?: 45) * 1000, beatOf(s.m))
        else got(s)
    } catch (e: HubRefused) {
        when (e.status) {
            409 -> if (e.signed && e.code == "device_limit") LeaseResult.DeviceLimit
                   else LeaseResult.Busy((Json.parseObj(e.body)?.get("holders") as? List<*>)?.mapNotNull { Json.s(it as? Map<*, *>, "device") }.orEmpty())
            404 -> LeaseResult.NoLogins
            else -> throw e
        }
    }

    /** A pending lease: Got once the handover is safe, null while waiting, Busy when the hub dropped it. While
     *  waiting, [onWait] gets the hub's `wait_s` (the longest the handover can still take; 1.35 countdown). */
    fun claim(leaseId: String, onWait: (Int) -> Unit = {}): LeaseResult? = try {
        val s = signed("POST", "/v1/lease/claim", { Json.obj("lease_id" to leaseId) })
        if (s.m["pending"] == true) { Json.l(s.m, "wait_s")?.let { onWait(it.coerceIn(0, 600).toInt()) }; null } else got(s)
    } catch (e: HubRefused) {
        if (e.status == 410 || e.status == 404) LeaseResult.Busy(emptyList()) else throw e
    }

    sealed interface Beat {
        data class Renewed(val beatMs: Long) : Beat
        data object Gone : Beat
        /** The hub gave this login to a priority TV, [by] (its name). Stop at once, then release. */
        data class Revoked(val by: String) : Beat
    }

    /** One heartbeat. IOException: couldn't tell (retry within the lease's time). Only a signed answer counts. */
    /** [role] (1.35): "live" or "multiview", this lease's tile role; the hub prefers a multiview tile as a victim. */
    fun beat(leaseId: String, role: String? = null): Beat = try {
        Beat.Renewed(beatOf(call("POST", "/v1/lease/heartbeat", if (role == null) Json.obj("lease_id" to leaseId) else Json.obj("lease_id" to leaseId, "purpose" to role))))
    } catch (e: HubRefused) {
        // 1.18 (recheck N2): an unsigned refusal (401, 429) could come from anyone on the LAN, so it says nothing about
        // the lease. It's "couldn't tell": the stream keeps playing and retries until the lease's own deadline.
        if (!e.signed) throw IOException("unsigned refusal from the hub")
        val by = (Json.parseObj(e.body)?.get("revoked") as? Map<*, *>)?.let { Json.s(it, "by") }
        // H5: only the hub's signed 410 revokes. Any other signed refusal means the lease is gone.
        if (e.status == 410 && e.code == "revoked") Beat.Revoked(HubCore.clean(by).ifBlank { "another TV" }) else Beat.Gone
    }

    /** True: renewed. False: the hub says the lease is gone (or revoked). IOException: couldn't tell. */
    fun heartbeat(leaseId: String): Boolean = beat(leaseId) is Beat.Renewed
    fun release(leaseId: String) { runCatching { call("POST", "/v1/lease/release", Json.obj("lease_id" to leaseId)) } }

    // ---------------------------------------------------------------- streams on this TV (1.17, Pi hub)

    data class StreamUse(val device: String, val login: String, val thisTv: Boolean)
    data class Streams(val homeLogin: String?, val priority: Boolean, val priorityTvExists: Boolean, val pinSet: Boolean, val pinLocked: Boolean,
                       val logins: List<LoginLabel>, val uses: List<StreamUse>, val setupUntil: Long? = null)

    /** Labels and hosts only. Null: this hub doesn't do stream priority (the built-in hub, or an older Pi hub). */
    fun streams(): Streams? = try {
        val m = call("GET", "/v1/streams")
        Streams(Json.s(m, "home_login"), m["priority"] == true, m["priority_tv_exists"] == true, m["pin_set"] == true, m["pin_locked"] == true,
            (m["logins"] as? List<*>)?.filterIsInstance<Map<*, *>>()?.mapNotNull { LoginLabel(Json.s(it, "id") ?: return@mapNotNull null, HubCore.clean(Json.s(it, "label")).ifBlank { "Login" }, Json.s(it, "host")) }.orEmpty(),
            (m["streams"] as? List<*>)?.filterIsInstance<Map<*, *>>()?.map { StreamUse(HubCore.clean(Json.s(it, "device")), HubCore.clean(Json.s(it, "login")), it["this_tv"] == true) }.orEmpty(),
            Json.l(m, "setup_until"))
    } catch (e: HubRefused) { if (e.status == 404) null else throw e }

    /** This TV's own home login (null: no preference). Needs no PIN: it decides nothing for any other TV. */
    fun setHomeLogin(loginId: String?) { call("POST", "/v1/streams/home", Json.obj("login_id" to loginId)) }

    /** A household change behind the admin PIN, sealed to the pinned hub key with the PIN inside. The hub checks it.
     *  Returns null when done, else the hub's error code (wrong_pin, no_pin_set, pin_locked, ...). */
    fun household(pin: String?, op: String, vararg fields: Pair<String, Any?>): String? = try {
        sealed("/v1/streams/household", "edit_enc", Json.obj(listOf("op" to op, "pin" to pin) + fields.toList())); null
    } catch (e: HubRefused) { e.code ?: "refused" }

    /** 1.38: the first household PIN, from the TV that paired with the hub's setup code (within 60 minutes, once).
     *  Sealed with only {op, new_pin}. Null when done, else the hub's error code. */
    fun createPin(newPin: String): String? = try {
        sealed("/v1/streams/household", "edit_enc", Json.obj("op" to "create_pin", "new_pin" to newPin)); null
    } catch (e: HubRefused) { e.code ?: "refused" }

    data class TvCode(val code: String, val expires: Long, val fingerprint: String?)

    /** 1.38 Add a TV: a one-time TV code behind the PIN, encrypted to this TV (never in a plain answer). */
    fun tvCode(pin: String): Pair<TvCode?, String?> = try {
        val s = sealed("/v1/streams/household", "edit_enc", Json.obj("op" to "tv_code", "pin" to pin))
        val m = s.decrypt(Json.s(s.m, "code_enc")) ?: throw HubUntrusted()
        val code = Json.s(m, "code")?.takeIf { it.length == 8 && it.all(Char::isDigit) } ?: throw HubUntrusted()
        TvCode(code, Json.l(m, "expires") ?: 0L, Json.s(m, "fingerprint")) to null
    } catch (e: HubRefused) { null to (e.code ?: "refused") }

    /** 1.38: this TV's own name on the hub. Null when done, else the hub's error code (name_taken, ...). */
    fun renameSelf(name: String): String? = try { call("POST", "/v1/device/name", Json.obj("name" to name)); null }
        catch (e: HubRefused) { e.code ?: "refused" }

    companion object {
        /** 1.50: the changes in one sync request, in bytes: half of what the hubs take. */
        const val SLICE_BYTES = 128 * 1024
        const val OTHER_HUB = "Another hub is at your hub's address"
        /**
         * "Move hub here": [newHub] pairs with the old hub using its move code, takes the export (device keys
         * included, so every device's credentials keep working), and tells the old hub where it went, handing it
         * device credentials of its own (encrypted for it) so it can carry on as a normal device. Returns the old hub's id.
         */
        fun moveHub(newHub: HubCore, old: HubTransport, code: String, newUrl: String): String {
            val scratch = RecordStore("move-" + newHub.hubId)
            val c = SyncClient(scratch, old, null)
            val info = c.pair(code, newHub.name)
            if (info.role != "hub") throw HubRefused(403, "not_a_move_code", "")
            val exp = c.signed("GET", "/v1/admin/export")
            val private = exp.decrypt(Json.s(exp.m, "private_enc")) ?: throw HubUntrusted("The export didn't decrypt")
            if (!newHub.importFrom(Json.obj(exp.m.entries.map { it.key.toString() to it.value }), private)) throw HubRefused(500, "import_failed", "")
            val (oldId, oldSecret) = newHub.mintDevice(Json.s(exp.m, "name") ?: "Old hub")
            c.signed("POST", "/v1/admin/moved", { nonce ->
                val enc = Hsc1.encrypt(HubSig.payloadKey(info.creds.key, nonce), Json.obj("device_id" to oldId, "secret" to oldSecret).toByteArray())
                Json.obj("moved_to" to newUrl, "hub_id" to newHub.hubId, "device_enc" to enc)
            })
            return info.creds.hubId
        }
    }
}

/** Export and import: profiles, lists, history, resume and teams; logins only if asked, under a passphrase. */
object Backup {
    class WrongPassphrase : IOException("Wrong passphrase")
    class NotABackup : IOException("Not a Cats Eye backup")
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
        val m = Json.parseObj(json) ?: throw NotABackup()
        if (Json.s(m, "format") != "catseye-backup") throw NotABackup()
        val enc = m["logins"] as? Map<*, *>
        val logins = if (enc != null && !passphrase.isNullOrEmpty()) (Passphrase.decrypt(passphrase, enc) ?: throw WrongPassphrase()).let { String(it) } else null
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
