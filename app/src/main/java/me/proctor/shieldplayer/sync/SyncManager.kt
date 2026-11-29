package me.proctor.shieldplayer.sync

import android.content.Context
import android.content.Intent
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import me.proctor.shieldplayer.AccountCheck
import me.proctor.shieldplayer.Credentials
import me.proctor.shieldplayer.DemoMode
import me.proctor.shieldplayer.PhoneSignInServer
import me.proctor.shieldplayer.XtreamClient
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.security.SecureRandom

/** One provider login in the shared pool. */
data class PoolLogin(val id: String, val label: String, val server: String, val username: String, val password: String) {
    fun creds() = Credentials(server, username, password)
    fun toMap() = mapOf("id" to id, "label" to label, "server" to server, "username" to username, "password" to password)

    companion object {
        fun from(m: Map<*, *>): PoolLogin? = PoolLogin(Json.s(m, "id") ?: return null, Json.s(m, "label") ?: "Login", Json.s(m, "server") ?: return null,
            Json.s(m, "username") ?: return null, Json.s(m, "password") ?: "")
        fun list(json: String?): List<PoolLogin> = (Json.parseObj(json)?.get("logins") as? List<*>)?.filterIsInstance<Map<*, *>>()?.mapNotNull { from(it) }.orEmpty()
    }
}

/** Decides whether a login is busy outside Cats Eye (another app or device), from the provider's own counts. */
object LeasePolicy {
    fun busyOutside(check: AccountCheck?): Boolean = check != null && check.authOk && check.active && check.activeConnections >= check.maxConnections

    fun busyMessage(holders: List<String>): String {
        val names = holders.distinct()
        return if (names.isEmpty()) "Both streams are in use." else "Both streams are in use (${names.joinToString(" and ")})."
    }
}

/**
 * Sync for the whole app process: the device's record store, its hub (none, another device, or this device),
 * the background sync loop, mDNS, the login pool and stream leases. The app keeps working without a hub.
 */
class SyncManager private constructor(private val ctx: Context) {
    companion object {
        @Volatile private var instance: SyncManager? = null
        fun get(ctx: Context): SyncManager = instance ?: synchronized(this) { instance ?: SyncManager(ctx.applicationContext).also { instance = it } }
        const val SERVICE = "_catseye._tcp."
        const val NOTE = "Sync only works while your hub device is on. If it's off, this device keeps working and catches up later."
        const val PORT = 8765
    }

    enum class Mode { NONE, CLIENT, SELF }
    data class Status(val text: String, val ok: Boolean, val lastSync: Long, val pending: Int)
    data class Found(val name: String, val url: String, val hubId: String?, val replaces: String?)

    private val sp = ctx.getSharedPreferences("sync", Context.MODE_PRIVATE)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val dir = File(ctx.filesDir, "sync").apply { mkdirs() }
    val deviceId: String = sp.getString("device_id", null) ?: newId(8).also { sp.edit().putString("device_id", it).apply() }

    var deviceName: String
        get() = sp.getString("device_name", null) ?: (Build.MODEL?.takeIf { it.isNotBlank() } ?: "TV")
        set(v) { sp.edit().putString("device_name", v.trim().take(40)).apply() }

    private var saveJob: Job? = null
    private var syncJob: Job? = null
    val store = RecordStore(deviceId, save = { json -> scheduleSave(json); onLocalChange() })

    var mode: Mode
        get() = runCatching { Mode.valueOf(sp.getString("mode", "NONE")!!) }.getOrDefault(Mode.NONE)
        private set(v) { sp.edit().putString("mode", v.name).apply() }
    var hubUrl: String? get() = sp.getString("hub_url", null); private set(v) { sp.edit().putString("hub_url", v).apply() }
    private var token: String? get() = sp.getString("hub_token", null); set(v) { sp.edit().putString("hub_token", v).apply() }
    /** Who's watching on this device (profiles are shared; the choice is per device). */
    var currentProfile: String? get() = sp.getString("profile", null); set(v) { sp.edit().putString("profile", v).apply() }
    /** Old per-login data already moved into a profile on this device. */
    fun migrated(account: String) = sp.getBoolean("migrated_$account", false)
    fun markMigrated(account: String) { sp.edit().putBoolean("migrated_$account", true).apply() }
    var hubId: String? get() = sp.getString("hub_id", null); private set(v) { sp.edit().putString("hub_id", v).apply() }
    var hubName: String? get() = sp.getString("hub_name", null); private set(v) { sp.edit().putString("hub_name", v).apply() }

    val status = MutableStateFlow(Status("Not syncing: this device keeps everything itself.", true, 0, 0))
    /** Bumped when synced data changed underneath the app (the app re-reads its lists). */
    val dataVersion = MutableStateFlow(0)
    val discovered = MutableStateFlow<List<Found>>(emptyList())

    private var core: HubCore? = null
    private var server: MiniHttp? = null
    private var started = false
    private var applyingRemote = false

    private fun newId(n: Int) = ByteArray(n).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }

    // ---------------------------------------------------------------- start

    @Synchronized fun start() {
        if (started) return
        started = true
        File(dir, "records.json").takeIf { it.isFile }?.let { f -> runCatching { applyingRemote = true; store.load(f.readText()) }; applyingRemote = false }
        if (mode == Mode.SELF) runCatching { startSelfHub() } else runCatching { serveForwardingNote() }
        scope.launch { while (true) { if (mode != Mode.NONE) syncNow(); delay(60_000) } }
        discover()
        refreshStatus()
    }

    private fun scheduleSave(json: String) {
        saveJob?.cancel()
        saveJob = scope.launch {
            delay(400)
            val tmp = File(dir, "records.json.tmp"); tmp.writeText(json)
            tmp.renameTo(File(dir, "records.json"))
        }
    }

    private fun onLocalChange() {
        if (applyingRemote || mode == Mode.NONE) return
        syncJob?.cancel()
        syncJob = scope.launch { delay(2_000); syncNow() }
    }

    private val coreTransport = HubTransport { m, p, b, t -> core?.handle(m, p, t?.let { "Bearer $it" }, b, InetAddress.getLoopbackAddress()) ?: throw IOException("hub stopped") }

    private fun client(): SyncClient? = when (mode) {
        Mode.NONE -> null
        Mode.CLIENT -> hubUrl?.let { SyncClient(store, HttpTransport(it), token) }
        Mode.SELF -> SyncClient(store, coreTransport, token)
    }

    // ---------------------------------------------------------------- sync

    @Synchronized fun syncNow(): Boolean {
        val c = client() ?: return false
        return try {
            applyingRemote = true
            val changed = c.sync()
            applyingRemote = false
            pullSecrets(c)
            sp.edit().putLong("last_sync", System.currentTimeMillis()).apply()
            if (changed > 0) dataVersion.value++
            refreshStatus()
            true
        } catch (m: HubMoved) {
            applyingRemote = false
            if (m.url.isNotBlank()) { hubUrl = m.url; m.hubId?.let { hubId = it }; status.value = status.value.copy(text = "Your hub moved. Following it…") }
            false
        } catch (e: IOException) {
            applyingRemote = false
            status.value = Status("Hub not reachable right now. This device keeps working and catches up later.", false, sp.getLong("last_sync", 0), store.dirtyCount())
            repointFromDiscovery()
            false
        } catch (e: HubRefused) {
            applyingRemote = false
            status.value = Status(if (e.status == 401) "This device isn't paired with the hub any more. Pair again in Settings." else "The hub refused the sync (error ${e.status}).", false, sp.getLong("last_sync", 0), store.dirtyCount())
            false
        }
    }

    fun refreshStatus() {
        val last = sp.getLong("last_sync", 0)
        val ago = if (last == 0L) "not yet" else ((System.currentTimeMillis() - last) / 1000).let { if (it < 90) "$it s ago" else "${it / 60} min ago" }
        status.value = when (mode) {
            Mode.NONE -> Status("Not syncing: this device keeps everything itself.", true, last, 0)
            Mode.CLIENT -> Status("Synced $ago with ${hubName ?: "your hub"}.", true, last, store.dirtyCount())
            Mode.SELF -> Status("This device is the hub (${core?.deviceList()?.size ?: 0} devices paired). Synced $ago.", true, last, store.dirtyCount())
        }
    }

    // ---------------------------------------------------------------- pairing and hub roles

    sealed interface PairResult {
        data object Done : PairResult
        data class Ask(val plan: ProfileMerge.Plan, val names: Map<String, String>) : PairResult
        data class Failed(val message: String) : PairResult
    }

    /** Pair with a hub at [url]; local data merges in (profiles by name; ambiguous ones are asked). */
    fun pair(url: String, code: String): PairResult = try {
        val c = SyncClient(store, HttpTransport(url.trimEnd('/')), null)
        val r = c.pair(code.trim(), deviceName)
        token = c.token; hubUrl = url.trimEnd('/'); hubId = Json.s(r, "hub_id"); hubName = Json.s(r, "name"); mode = Mode.CLIENT
        finishJoin(c, null)
    } catch (e: HubRefused) {
        PairResult.Failed(when (e.code) { "wrong_code" -> "That code didn't match. Check the code on the hub."; "too_many_attempts" -> "Too many tries. Wait a minute."; else -> "The hub said no (${e.status})." })
    } catch (e: IOException) {
        PairResult.Failed("Can't reach the hub at that address.")
    }

    /** Continue a join after the viewer answered the profile question ([choices]: local id -> remote id or "new"). */
    fun finishJoin(c0: SyncClient?, choices: Map<String, String>?): PairResult {
        val c = c0 ?: client() ?: return PairResult.Failed("No hub")
        applyingRemote = true
        val plan = try { c.join { choices } } finally { applyingRemote = false }
        dataVersion.value++
        refreshStatus()
        if (plan != null) {
            val names = ProfileMerge.profilesIn(store.all() + c.peek()).associate { it.id to it.name }
            return PairResult.Ask(plan, names)
        }
        pushLocalPool(c)
        pullSecrets(c)
        sp.edit().putLong("last_sync", System.currentTimeMillis()).apply()
        refreshStatus()
        return PairResult.Done
    }

    private fun hubKey(): ByteArray {
        // Kept apart from the hub's state file, in no-backup storage.
        val f = File(ctx.noBackupFilesDir, "hub.key")
        if (!f.isFile) f.writeBytes(ByteArray(32).also { SecureRandom().nextBytes(it) })
        return f.readBytes()
    }

    private fun hubStateFile() = File(File(ctx.filesDir, "hub").apply { mkdirs() }, "state.json")

    /** "This device is the hub": starts the built-in hub, seeds it with this device's data, keeps it reachable. */
    @Synchronized fun becomeHub(): Boolean {
        // This device handed the hub on earlier: start a fresh hub rather than reviving the forwarding note.
        if (core?.movedTo != null || (core == null && hubStateFile().isFile && Json.s(Json.parseObj(hubStateFile().readText()), "moved_to") != null)) {
            stopSelfHub(); core = null; hubStateFile().delete(); sp.edit().remove("own_hub_id").apply(); token = null
        }
        val c = core ?: HubCore(sp.getString("own_hub_id", null) ?: newId(8).also { sp.edit().putString("own_hub_id", it).apply() },
            deviceName, hubKey(), persist = { json -> hubStateFile().writeText(json) }).also { h ->
            hubStateFile().takeIf { it.isFile }?.let { h.loadState(it.readText()) }
            core = h
        }
        if (mode != Mode.SELF || token == null) {
            // Logins this device already had go into the hub's pool.
            val local = PoolLogin.list(sp.getString("pool", null))
            if (local.isNotEmpty() && c.logins().isEmpty()) c.writeSecrets(Json.obj("logins" to local.map { it.toMap() }))
            token = c.mintDevice(deviceName).second
            mode = Mode.SELF; hubId = c.hubId; hubName = deviceName; hubUrl = null
            applyingRemote = true
            runCatching { SyncClient(store, coreTransport, token).join { null } }
            applyingRemote = false
        }
        startSelfHub()
        return true
    }

    private fun startSelfHub() {
        val c = core ?: run { becomeHub(); return }
        c.onMoved = { url, newToken ->
            // Another hub took over: become a normal device of it. The server keeps answering "moved" (the
            // forwarding note) so other devices follow; the foreground service and mDNS stop.
            scope.launch {
                unregisterNsd(); runCatching { ctx.stopService(Intent(ctx, HubService::class.java)) }
                hubUrl = url; token = newToken; mode = Mode.CLIENT; hubName = "new hub"; syncNow()
            }
        }
        if (server == null) {
            server = MiniHttp(4 * 1024 * 1024) { r -> val resp = c.handle(r.method, r.path, r.headers["authorization"], r.body, r.source); MiniHttp.Resp.json(resp.status, resp.json) }
                .takeIf { it.start(null, listOf(PORT, PORT + 1, PORT + 2)) }
            registerNsd()
        }
        runCatching { ctx.startForegroundService(Intent(ctx, HubService::class.java)) }
    }

    /** After this device handed the hub on, keep answering "moved" for two weeks so stragglers find the new hub. */
    private fun serveForwardingNote() {
        val f = hubStateFile().takeIf { it.isFile } ?: return
        val stateJson = f.readText()
        val st = Json.parseObj(stateJson) ?: return
        if (Json.s(st, "moved_to") == null || System.currentTimeMillis() - f.lastModified() > 14 * 86_400_000L) return
        val c = HubCore(Json.s(st, "hub_id") ?: return, deviceName, hubKey()).also { it.loadState(stateJson) }
        core = c
        server = MiniHttp(64 * 1024) { r -> val resp = c.handle(r.method, r.path, r.headers["authorization"], r.body, r.source); MiniHttp.Resp.json(resp.status, resp.json) }
            .takeIf { it.start(null, listOf(PORT, PORT + 1, PORT + 2)) }
    }

    private fun stopSelfHub() {
        server?.stop(); server = null
        unregisterNsd()
        runCatching { ctx.stopService(Intent(ctx, HubService::class.java)) }
    }

    /** Stop syncing. Everything stays on this device. */
    @Synchronized fun leaveHub() {
        if (mode == Mode.SELF || core?.movedTo != null) stopSelfHub()
        mode = Mode.NONE; token = null; hubUrl = null; hubId = null; hubName = null
        refreshStatus()
    }

    fun pairingCode(): String? = core?.takeIf { mode == Mode.SELF && it.movedTo == null }?.currentCode()
    fun selfUrl(): String? = server?.let { s -> PhoneSignInServer.lanAddress()?.hostAddress?.let { "http://$it:${s.port}" } }
    fun pairedDevices(): List<String> = core?.deviceList()?.map { it.name }.orEmpty()

    /** "Move hub here": this device becomes the hub and takes everything from the old one. */
    @Synchronized fun moveHubHere(oldUrl: String, code: String): String {
        val wasClientOf = hubUrl
        becomeHub()
        val c = core ?: return "Couldn't start the hub here."
        return try {
            SyncClient.moveHub(c, HttpTransport(oldUrl.trimEnd('/')), code.trim(), selfUrl() ?: "")
            syncNow()
            dataVersion.value++
            "Moved. This device is the hub now (${c.recordCount()} items)."
        } catch (e: HubRefused) {
            if (wasClientOf != null) { /* keep running as hub; data already here */ }
            "The old hub said no (${e.code ?: e.status}). Check its pairing code."
        } catch (e: IOException) { "Can't reach the old hub." }
    }

    // ---------------------------------------------------------------- logins and secrets

    fun pool(): List<PoolLogin> = PoolLogin.list(sp.getString("pool", null))

    /** Joining a hub never drops logins this device already had: they're added to the hub's pool first. */
    private fun pushLocalPool(c: SyncClient) {
        runCatching {
            val local = pool()
            val st = me.proctor.shieldplayer.subs.SubtitleSettings(ctx)
            val hub = c.secrets()
            val hubLogins = (hub["logins"] as? List<*>)?.filterIsInstance<Map<*, *>>()?.mapNotNull { PoolLogin.from(it) }.orEmpty()
            val merged = (hubLogins + local).distinctBy { it.id }
            val hubOs = hub["opensubtitles"] as? Map<*, *>
            val os = if (hubOs.isNullOrEmpty() && st.hasKey) mapOf("key" to st.apiKey, "username" to st.username, "password" to st.password) else hubOs
            if (merged.size != hubLogins.size || os !== hubOs) c.putSecrets(Json.obj("logins" to merged.map { it.toMap() }, "opensubtitles" to os))
        }
    }

    private fun pullSecrets(c: SyncClient) {
        runCatching {
            val s = c.secrets()
            sp.edit().putString("pool", Json.obj("logins" to (s["logins"] as? List<*>).orEmpty())).apply()
            (s["opensubtitles"] as? Map<*, *>)?.let { os ->
                val st = me.proctor.shieldplayer.subs.SubtitleSettings(ctx)
                Json.s(os, "key")?.takeIf { it.isNotBlank() && st.apiKey.isBlank() }?.let { st.apiKey = it }
                Json.s(os, "username")?.takeIf { it.isNotBlank() && st.username.isBlank() }?.let { st.username = it }
                Json.s(os, "password")?.takeIf { it.isNotEmpty() && st.password.isEmpty() }?.let { st.password = it }
            }
        }
    }

    /** Replaces the pool (setup page). Goes to the hub when there is one, and is kept on this device too. */
    fun savePool(logins: List<PoolLogin>, opensubtitles: Map<String, String>? = null): Boolean {
        val c = client()
        val os = opensubtitles ?: (runCatching { c?.secrets()?.get("opensubtitles") }.getOrNull() as? Map<*, *>)?.entries?.associate { it.key.toString() to it.value.toString() }
        val json = Json.obj("logins" to logins.map { it.toMap() }, "opensubtitles" to os)
        sp.edit().putString("pool", Json.obj("logins" to logins.map { it.toMap() })).apply()
        return c == null || runCatching { c.putSecrets(json) }.isSuccess
    }

    // ---------------------------------------------------------------- leases

    sealed interface Access {
        data class Ok(val creds: Credentials, val leaseId: String?, val label: String?) : Access
        data class Busy(val message: String) : Access
    }

    private val heartbeats = HashMap<String, Job>()

    /**
     * A login for one stream. With a hub: lease a free login (heartbeat every 15 s), skipping any the provider
     * says is busy outside Cats Eye. Without a hub, or if it's unreachable: this device's own login.
     */
    fun acquire(own: Credentials, purpose: String): Access {
        val c = client() ?: return Access.Ok(own, null, null)
        val pool = pool().associateBy { it.id }
        val exclude = ArrayList<String>()
        repeat(4) {
            val r = try { c.lease(purpose, exclude) } catch (e: Exception) { return Access.Ok(own, null, null) }
            when (r) {
                is SyncClient.LeaseResult.NoLogins -> return Access.Ok(own, null, null)
                is SyncClient.LeaseResult.Busy -> return Access.Busy(LeasePolicy.busyMessage(r.holders))
                is SyncClient.LeaseResult.Got -> {
                    // The pool may be stale: refresh once from the hub if the leased login isn't known here.
                    val login = pool[r.loginId] ?: run { pullSecrets(c); pool().firstOrNull { it.id == r.loginId } }
                    if (login == null) { c.release(r.leaseId); return Access.Ok(own, null, null) }
                    val check = if (DemoMode.isDemo(login.server)) null else runCatching { XtreamClient(login.creds()).accountCheck() }.getOrNull()
                    if (LeasePolicy.busyOutside(check)) { c.release(r.leaseId); exclude += r.loginId; return@repeat }
                    heartbeats[r.leaseId] = scope.launch { while (true) { delay(15_000); if (!c.heartbeat(r.leaseId)) break } }
                    val creds = if (DemoMode.isDemo(login.server)) DemoMode.credentials(login.server, login.username) else login.creds()
                    return Access.Ok(creds, r.leaseId, login.label)
                }
            }
        }
        return Access.Busy(LeasePolicy.busyMessage(emptyList()))
    }

    fun release(leaseId: String?) {
        leaseId ?: return
        heartbeats.remove(leaseId)?.cancel()
        scope.launch { client()?.release(leaseId) }
    }

    // ---------------------------------------------------------------- backup

    fun exportBackup(includeLogins: Boolean, passphrase: String?): String =
        Backup.export(store, if (includeLogins) Json.obj("logins" to pool().map { it.toMap() }) else null, passphrase)

    /** Returns null when done, or a plan to ask about. */
    fun importBackup(json: String, passphrase: String?, choices: Map<String, String>?): ProfileMerge.Plan? {
        val contents = Backup.read(json, passphrase)
        applyingRemote = true
        val plan = try { Backup.importInto(store, contents) { choices } } finally { applyingRemote = false }
        if (plan == null) {
            contents.logins?.let { l -> savePool((pool() + PoolLogin.list(l)).distinctBy { it.id }) }
            dataVersion.value++
            onLocalChange()
        }
        return plan
    }

    // ---------------------------------------------------------------- mDNS

    private val nsd by lazy { ctx.getSystemService(Context.NSD_SERVICE) as NsdManager }
    private var regListener: NsdManager.RegistrationListener? = null

    private fun registerNsd() {
        val c = core ?: return
        val info = NsdServiceInfo().apply {
            serviceName = "Cats Eye hub ${deviceName.take(20)}"; serviceType = SERVICE; port = server?.port ?: PORT
            setAttribute("v", "1"); setAttribute("hub_id", c.hubId); c.replaces?.let { setAttribute("replaces", it) }
        }
        val l = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(i: NsdServiceInfo) {}
            override fun onRegistrationFailed(i: NsdServiceInfo, e: Int) {}
            override fun onServiceUnregistered(i: NsdServiceInfo) {}
            override fun onUnregistrationFailed(i: NsdServiceInfo, e: Int) {}
        }
        runCatching { nsd.registerService(info, NsdManager.PROTOCOL_DNS_SD, l); regListener = l }
    }

    private fun unregisterNsd() { regListener?.let { runCatching { nsd.unregisterService(it) } }; regListener = null }

    @Suppress("DEPRECATION")
    fun discover() {
        val l = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(t: String) {}
            override fun onDiscoveryStopped(t: String) {}
            override fun onStartDiscoveryFailed(t: String, e: Int) {}
            override fun onStopDiscoveryFailed(t: String, e: Int) {}
            override fun onServiceLost(i: NsdServiceInfo) {}
            override fun onServiceFound(i: NsdServiceInfo) {
                runCatching {
                    nsd.resolveService(i, object : NsdManager.ResolveListener {
                        override fun onResolveFailed(i: NsdServiceInfo, e: Int) {}
                        override fun onServiceResolved(r: NsdServiceInfo) {
                            val host = r.host?.hostAddress ?: return
                            val attr = r.attributes.mapValues { String(it.value ?: ByteArray(0)) }
                            val f = Found(r.serviceName, "http://${if (host.contains(':')) "[$host]" else host}:${r.port}", attr["hub_id"], attr["replaces"])
                            if (f.hubId == core?.hubId) return
                            discovered.value = (discovered.value.filter { it.url != f.url } + f)
                        }
                    })
                }
            }
        }
        runCatching { nsd.discoverServices(SERVICE, NsdManager.PROTOCOL_DNS_SD, l) }
    }

    /** If our hub went quiet, look for it (or its replacement) on the network. */
    private fun repointFromDiscovery() {
        if (mode != Mode.CLIENT) return
        val known = hubId ?: return
        discovered.value.firstOrNull { it.replaces == known || (it.hubId == known && it.url != hubUrl) }?.let { f ->
            hubUrl = f.url; f.hubId?.let { hubId = it }
        }
    }
}
